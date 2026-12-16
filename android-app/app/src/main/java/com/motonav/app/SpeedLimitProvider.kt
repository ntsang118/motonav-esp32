package com.motonav.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lay toc do gioi han (maxspeed) cua doan duong hien tai tu OpenStreetMap Overpass API.
 * Gioi han tan suat truy van (moi 15s hoac di chuyen > 150m) de nhe pin va tranh qua tai API.
 */
class SpeedLimitProvider {

    @Volatile var currentLimitKmh: Int? = null
        private set

    private var lastQueryPos: LatLon? = null
    private var lastQueryTimeMs: Long = 0L
    @Volatile private var querying = false

    private val NUM_REGEX = Regex("(\\d+)")

    fun shouldQuery(pos: LatLon): Boolean {
        if (querying) return false
        val now = System.currentTimeMillis()
        if (now - lastQueryTimeMs < 15_000L) return false
        val prev = lastQueryPos ?: return true
        return Router.haversineM(prev.lat, prev.lon, pos.lat, pos.lon) >= 150.0 ||
                (now - lastQueryTimeMs >= 45_000L)
    }

    fun refreshBlocking(pos: LatLon) {
        if (!shouldQuery(pos)) return
        querying = true
        lastQueryPos = pos
        lastQueryTimeMs = System.currentTimeMillis()
        try {
            val q = "[out:json][timeout:6];way(around:25,${pos.lat},${pos.lon})[highway][maxspeed];out tags 1;"
            val url = "https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(q, "UTF-8")
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("User-Agent", "MotoNavAndroid/1.0")
            }
            val body = conn.inputStream.bufferedReader().readText()
            conn.disconnect()

            val elements = JSONObject(body).optJSONArray("elements")
            if (elements != null && elements.length() > 0) {
                val tags = elements.getJSONObject(0).optJSONObject("tags")
                val raw = tags?.optString("maxspeed", "").orEmpty()
                currentLimitKmh = parseMaxSpeed(raw)
            } else {
                currentLimitKmh = null
            }
        } catch (_: Exception) {
            // Giu gia tri cu neu mang yeu
        } finally {
            querying = false
        }
    }

    private fun parseMaxSpeed(raw: String): Int? {
        if (raw.isBlank()) return null
        val lower = raw.lowercase()
        if (lower.contains("urban")) return 50
        if (lower.contains("rural")) return 60
        val num = NUM_REGEX.find(lower)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        // Neu ghi mph thi doi sang km/h
        val kmh = if (lower.contains("mph")) (num * 1.609).toInt() else num
        return kmh.takeIf { it in 20..120 }
    }
}
