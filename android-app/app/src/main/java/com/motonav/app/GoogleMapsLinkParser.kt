package com.motonav.app

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Giai ma link chia se tu Google Maps (maps.app.goo.gl, google.com/maps, geo:lat,lon)
 * hoac tim kiem dia diem tai Viet Nam qua Nominatim OSM.
 */
object GoogleMapsLinkParser {

    private val COORD_AT_REGEX = Regex("@(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)")
    private val COORD_Q_REGEX = Regex("[?&](?:q|query|ll)=(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)")
    private val COORD_3D4D_REGEX = Regex("!3d(-?\\d+\\.\\d+)!4d(-?\\d+\\.\\d+)")
    private val COORD_RAW_REGEX = Regex("(-?\\d+\\.\\d+)\\s*,\\s*(-?\\d+\\.\\d+)")
    private val URL_REGEX = Regex("https?://\\S+")

    fun resolveDestination(rawInput: String): LatLon? {
        val text = rawInput.trim()
        if (text.isEmpty()) return null

        // 1) Kiem tra toa do truc tiep trong chuoi (VD: geo:10.77,106.70 hoac 10.77, 106.70)
        extractCoords(text)?.let { return it.copy(label = extractLabel(text)) }

        // 2) Neu co link Google Maps (VD: https://maps.app.goo.gl/xxx), theo redirect de lay toa do
        val urlMatch = URL_REGEX.find(text)
        if (urlMatch != null) {
            val resolvedUrl = followRedirects(urlMatch.value)
            extractCoords(resolvedUrl)?.let {
                val label = extractLabel(text).ifEmpty { "Điểm đến Google Maps" }
                return it.copy(label = label)
            }
        }

        // 3) Tim bang ten dia diem qua Nominatim (uu tien Viet Nam)
        val query = text.replace(URL_REGEX, "").trim().ifEmpty { text }
        return searchNominatim(query)
    }

    private fun extractCoords(s: String): LatLon? {
        COORD_3D4D_REGEX.find(s)?.let {
            return LatLon(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
        }
        COORD_Q_REGEX.find(s)?.let {
            return LatLon(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
        }
        COORD_AT_REGEX.find(s)?.let {
            return LatLon(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
        }
        COORD_RAW_REGEX.find(s)?.let {
            val lat = it.groupValues[1].toDouble()
            val lon = it.groupValues[2].toDouble()
            if (lat in -90.0..90.0 && lon in -180.0..180.0) {
                return LatLon(lat, lon)
            }
        }
        return null
    }

    private fun extractLabel(raw: String): String {
        val clean = raw.replace(URL_REGEX, "").trim()
        return clean.lines().firstOrNull { it.isNotBlank() }?.take(32) ?: ""
    }

    private fun followRedirects(startUrl: String): String {
        var current = startUrl
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return current
                    current = if (loc.startsWith("http")) loc else URL(URL(current), loc).toString()
                } else {
                    return current
                }
            } catch (_: Exception) {
                return current
            } finally {
                conn.disconnect()
            }
        }
        return current
    }

    private fun searchNominatim(query: String): LatLon? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://nominatim.openstreetmap.org/search?format=json&countrycodes=vn&limit=1&q=$encoded"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", "MotoNavAndroid/1.0")
        }
        return try {
            val body = conn.inputStream.bufferedReader().readText()
            val arr = JSONArray(body)
            if (arr.length() == 0) return null
            val item = arr.getJSONObject(0)
            val name = item.optString("display_name", query).substringBefore(",")
            LatLon(item.getDouble("lat"), item.getDouble("lon"), name)
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }
}
