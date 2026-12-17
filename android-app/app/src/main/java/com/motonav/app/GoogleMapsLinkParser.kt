package com.motonav.app

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Giai ma link chia se tu Google Maps (maps.app.goo.gl, google.com/maps, geo:lat,lon)
 * - Uu tien toa do ghim chinh xac (!3d...!4d... hoac ?q=lat,lon) truoc @lat,lon.
 * - Doc ca noi dung HTML trang redirect neu Google khong tra HTTP 302 truc tiep.
 * - Khi tim bang ten dia diem qua Nominatim, uu tien gan vi tri hien tai de tranh sai tinh/thanh.
 */
object GoogleMapsLinkParser {

    private val COORD_3D4D_REGEX = Regex("!3d(-?\\d+\\.\\d+)!4d(-?\\d+\\.\\d+)")
    private val COORD_Q_REGEX = Regex("[?&](?:q|query|ll|destination)=(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)")
    private val COORD_AT_REGEX = Regex("@(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)")
    private val COORD_RAW_REGEX = Regex("(-?\\d+\\.\\d+)\\s*,\\s*(-?\\d+\\.\\d+)")
    private val PLACE_NAME_REGEX = Regex("/maps/place/([^/@?]+)")
    private val URL_REGEX = Regex("https?://\\S+")

    fun resolveDestination(rawInput: String, nearPos: LatLon? = null): LatLon? {
        val text = rawInput.trim()
        if (text.isEmpty()) return null

        // 1) Toa do truc tiep trong chuoi (VD: geo:10.77,106.70 hoac 10.77, 106.70)
        extractCoords(text)?.let { return it.copy(label = extractLabel(text)) }

        // 2) Link chia se Google Maps (maps.app.goo.gl / google.com/maps)
        val urlMatch = URL_REGEX.find(text)
        if (urlMatch != null) {
            val (resolvedUrl, htmlSnippet) = followRedirectsAndRead(urlMatch.value)

            // Uu tien tim toa do ghim trong URL da giai ma, sau do trong noi dung HTML tra ve
            val coords = extractCoords(resolvedUrl) ?: extractCoords(htmlSnippet)
            if (coords != null) {
                val placeFromUrl = extractPlaceNameFromUrl(resolvedUrl)
                val label = extractLabel(text).ifEmpty { placeFromUrl }.ifEmpty { "Điểm đến Google Maps" }
                return coords.copy(label = label)
            }

            // Neu chi lay duoc ten dia diem tu URL /maps/place/..., tim lai bang Nominatim gan vi tri hien tai
            val placeFromUrl = extractPlaceNameFromUrl(resolvedUrl)
            if (placeFromUrl.isNotBlank()) {
                searchNominatim(placeFromUrl, nearPos)?.let { return it }
            }
        }

        // 3) Tim bang ten dia diem qua Nominatim (uu tien Viet Nam + gan vi tri hien tai)
        val query = text.replace(URL_REGEX, "").trim().ifEmpty { text }
        return searchNominatim(query, nearPos)
    }

    private fun extractCoords(s: String): LatLon? {
        if (s.isBlank()) return null
        // Lay !3d...!4d... CUOI CUNG (vi Google Maps dat ghim diem dich o cuoi URL)
        COORD_3D4D_REGEX.findAll(s).lastOrNull()?.let {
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

    private fun extractPlaceNameFromUrl(url: String): String {
        val m = PLACE_NAME_REGEX.find(url) ?: return ""
        return try {
            URLDecoder.decode(m.groupValues[1].replace('+', ' '), "UTF-8").take(40)
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractLabel(raw: String): String {
        val clean = raw.replace(URL_REGEX, "").trim()
        return clean.lines().firstOrNull { it.isNotBlank() }?.take(32) ?: ""
    }

    private fun followRedirectsAndRead(startUrl: String): Pair<String, String> {
        var current = startUrl
        repeat(8) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 7000
                readTimeout = 7000
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36"
                )
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return Pair(current, "")
                    current = if (loc.startsWith("http")) loc else URL(URL(current), loc).toString()
                } else {
                    val snippet = try {
                        conn.inputStream.bufferedReader().use { r ->
                            val buf = CharArray(16384)
                            val n = r.read(buf)
                            if (n > 0) String(buf, 0, n) else ""
                        }
                    } catch (_: Exception) {
                        ""
                    }
                    return Pair(current, snippet)
                }
            } catch (_: Exception) {
                return Pair(current, "")
            } finally {
                conn.disconnect()
            }
        }
        return Pair(current, "")
    }

    private fun searchNominatim(query: String, nearPos: LatLon?): LatLon? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val viewboxParam = if (nearPos != null) {
            val d = 0.5 // ~55km quanh vi tri hien tai de uu tien ket qua gan
            "&viewbox=${nearPos.lon - d},${nearPos.lat + d},${nearPos.lon + d},${nearPos.lat - d}"
        } else {
            ""
        }
        val url = "https://nominatim.openstreetmap.org/search?format=json&countrycodes=vn&limit=1&q=$encoded$viewboxParam"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", "MotoNavESP32/1.0 (+https://github.com/ntsang118/motonav-esp32)")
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
