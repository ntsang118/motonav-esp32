package com.motonav.app

import android.content.Context
import android.graphics.*
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

/**
 * Giao dien tran vien 320x240 phong cach hien dai (kinh mo + cum toc do tron + ban do Google Maps tieng Viet).
 */
class MapRenderer(context: Context) {

    companion object {
        const val WIDTH = 320
        const val HEIGHT = 240
        const val TILE_SIZE = 256
        const val ZOOM = 16 // Rong rai ~300m phia truoc, phu hop chay xe may
    }

    private val tileDir = File(context.cacheDir, "map_tiles_v3").apply { mkdirs() }
    private val memCache = object : LruCache<String, Bitmap>(64) {}
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val frameBitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(frameBitmap)

    private val paintBgDark = Paint().apply { color = Color.rgb(22, 30, 42) }
    private val paintBgLight = Paint().apply { color = Color.rgb(236, 238, 241) }

    // Bo loc chuyen tile Google Maps sang che do Dem (xanh than)
    private val paintDarkTile = Paint().apply {
        val cm = ColorMatrix(
            floatArrayOf(
                -0.86f, 0f, 0f, 0f, 228f,
                0f, -0.84f, 0f, 0f, 234f,
                0f, 0f, -0.78f, 0f, 242f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        colorFilter = ColorMatrixColorFilter(cm)
    }

    // Tuyen duong xanh duong noi bat
    private val paintRouteBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(18, 86, 196)
        style = Paint.Style.STROKE
        strokeWidth = 11f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintRouteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(37, 128, 255)
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintAltRoute = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 120, 144, 172)
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Vien thuoc gio / ETA tren cung
    private val paintTopPill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 22, 27, 36)
        style = Paint.Style.FILL
    }
    private val paintGreenDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(52, 211, 153)
        style = Paint.Style.FILL
    }
    private val paintTopPillText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
    }

    // The chi dan kinh mo den o day man hinh
    private val paintBottomGlass = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(218, 24, 30, 40)
        style = Paint.Style.FILL
    }
    private val paintBottomGlassBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(80, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val paintWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val paintArrowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintDistText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 21f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val paintStreetText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(220, 228, 238)
        textSize = 14f
    }

    // Bieu tuong xe
    private val paintPuckBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(37, 128, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val paintPuckArrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(26, 115, 232)
        style = Paint.Style.FILL
    }

    // Cum toc do tron xanh duong (giong anh mau) + bien bao vien do
    private val paintSpeedCircle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(37, 99, 235)
        style = Paint.Style.FILL
    }
    private val paintSpeedCircleWarn = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(220, 38, 38)
        style = Paint.Style.FILL
    }
    private val paintSpeedCircleBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val paintSpeedNum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val paintSpeedUnit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(219, 234, 254)
        textSize = 9f
        textAlign = Paint.Align.CENTER
    }
    private val paintLimitRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(220, 38, 38)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val paintLimitNum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(18, 18, 18)
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private fun latLonToGlobalPx(lat: Double, lon: Double, z: Int = ZOOM): Pair<Double, Double> {
        val latRad = Math.toRadians(lat)
        val n = 2.0.pow(z)
        val x = (lon + 180.0) / 360.0 * n * TILE_SIZE
        val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n * TILE_SIZE
        return Pair(x, y)
    }

    private fun getTileBitmap(z: Int, tx: Int, ty: Int): Bitmap? {
        val maxIdx = (1 shl z)
        if (ty < 0 || ty >= maxIdx) return null
        val wrappedTx = ((tx % maxIdx) + maxIdx) % maxIdx
        val key = "gm_${z}_${wrappedTx}_${ty}"
        memCache.get(key)?.let { return it }

        val file = File(tileDir, "$key.png")
        if (file.exists()) {
            val decoded = BitmapFactory.decodeFile(file.absolutePath)
            if (decoded != null) {
                memCache.put(key, decoded)
                return decoded
            } else {
                file.delete()
            }
        }

        val serverIdx = (wrappedTx + ty) and 3
        val urls = listOf(
            "https://mt$serverIdx.google.com/vt/lyrs=m&x=$wrappedTx&y=$ty&z=$z&hl=vi",
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/$z/$ty/$wrappedTx"
        )

        for (url in urls) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36"
                )
            }
            try {
                if (conn.responseCode == 200) {
                    val bytes = conn.inputStream.readBytes()
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        FileOutputStream(file).use { it.write(bytes) }
                        memCache.put(key, bmp)
                        return bmp
                    }
                }
            } catch (_: Exception) {
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    /**
     * Che do "Tong hanh trinh" (Overview) tran vien 320x240.
     */
    fun renderOverview(
        pos: LatLon,
        speedKmh: Int,
        speedLimitKmh: Int?,
        route: RouteData?,
        maneuver: NextManeuver,
        darkMode: Boolean = false,
        jpegQuality: Int = 72,
        altRoutes: List<RouteData> = emptyList()
    ): Pair<Bitmap, ByteArray> {
        val visibleH = 180f // Phan ban do phia tren the kinh mo
        val centerScreenX = WIDTH / 2f
        val centerScreenY = visibleH / 2f + 10f

        var overviewZoom = 13
        var centerLat = pos.lat
        var centerLon = pos.lon

        // Ve cac nhanh tuyen thay the bang net xam nhat (giong Google Maps)
        for (alt in altRoutes) {
            if (alt === route || alt.coords.size < 2) continue
            val altPath = Path()
            val step = max(1, alt.coords.size / 180)
            var idx = 0
            while (idx < alt.coords.size) {
                val pt = alt.coords[idx]
                val (gx, gy) = latLonToGlobalPx(pt.lat, pt.lon, overviewZoom)
                val rx = (gx - cx).toFloat()
                val ry = (gy - cy).toFloat()
                if (idx == 0) altPath.moveTo(rx, ry) else altPath.lineTo(rx, ry)
                idx += step
            }
            val lastAlt = alt.coords.last()
            val (lx, ly) = latLonToGlobalPx(lastAlt.lat, lastAlt.lon, overviewZoom)
            altPath.lineTo((lx - cx).toFloat(), (ly - cy).toFloat())
            canvas.drawPath(altPath, paintAltRoute)
        }

        if (route != null && route.coords.size >= 2) {
            var minLat = pos.lat
            var maxLat = pos.lat
            var minLon = pos.lon
            var maxLon = pos.lon
            for (pt in route.coords) {
                if (pt.lat < minLat) minLat = pt.lat
                if (pt.lat > maxLat) maxLat = pt.lat
                if (pt.lon < minLon) minLon = pt.lon
                if (pt.lon > maxLon) maxLon = pt.lon
            }
            centerLat = (minLat + maxLat) / 2.0
            centerLon = (minLon + maxLon) / 2.0

            overviewZoom = 6
            for (z in 15 downTo 6) {
                val (x1, y1) = latLonToGlobalPx(maxLat, minLon, z)
                val (x2, y2) = latLonToGlobalPx(minLat, maxLon, z)
                if (abs(x2 - x1) <= (WIDTH - 76) && abs(y2 - y1) <= (visibleH - 42)) {
                    overviewZoom = z
                    break
                }
            }
        }

        val (cx, cy) = latLonToGlobalPx(centerLat, centerLon, overviewZoom)
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), if (darkMode) paintBgDark else paintBgLight)

        canvas.save()
        canvas.translate(centerScreenX, centerScreenY)

        val cxTile = floor(cx / TILE_SIZE).toInt()
        val cyTile = floor(cy / TILE_SIZE).toInt()
        val tilePaint = if (darkMode) paintDarkTile else null
        for (dx in -1..1) {
            for (dy in -1..1) {
                val tx = cxTile + dx
                val ty = cyTile + dy
                val bmp = getTileBitmap(overviewZoom, tx, ty) ?: continue
                canvas.drawBitmap(bmp, (tx * TILE_SIZE - cx).toFloat(), (ty * TILE_SIZE - cy).toFloat(), tilePaint)
            }
        }

        // Ve cac nhanh tuyen thay the bang net xam nhat (giong Google Maps)
        for (alt in altRoutes) {
            if (alt === route || alt.coords.size < 2) continue
            val altPath = Path()
            val step = max(1, alt.coords.size / 180)
            var idx = 0
            while (idx < alt.coords.size) {
                val pt = alt.coords[idx]
                val (gx, gy) = latLonToGlobalPx(pt.lat, pt.lon, overviewZoom)
                val rx = (gx - cx).toFloat()
                val ry = (gy - cy).toFloat()
                if (idx == 0) altPath.moveTo(rx, ry) else altPath.lineTo(rx, ry)
                idx += step
            }
            val lastAlt = alt.coords.last()
            val (lx, ly) = latLonToGlobalPx(lastAlt.lat, lastAlt.lon, overviewZoom)
            altPath.lineTo((lx - cx).toFloat(), (ly - cy).toFloat())
            canvas.drawPath(altPath, paintAltRoute)
        }

        if (route != null && route.coords.size >= 2) {
            val path = Path()
            val step = max(1, route.coords.size / 250)
            var idx = 0
            while (idx < route.coords.size) {
                val pt = route.coords[idx]
                val (gx, gy) = latLonToGlobalPx(pt.lat, pt.lon, overviewZoom)
                val rx = (gx - cx).toFloat()
                val ry = (gy - cy).toFloat()
                if (idx == 0) path.moveTo(rx, ry) else path.lineTo(rx, ry)
                idx += step
            }
            val last = route.coords.last()
            val (lx, ly) = latLonToGlobalPx(last.lat, last.lon, overviewZoom)
            val destX = (lx - cx).toFloat()
            val destY = (ly - cy).toFloat()
            path.lineTo(destX, destY)

            paintRouteBorder.strokeWidth = 8f
            paintRouteFill.strokeWidth = 5f
            canvas.drawPath(path, paintRouteBorder)
            canvas.drawPath(path, paintRouteFill)
            paintRouteBorder.strokeWidth = 11f
            paintRouteFill.strokeWidth = 7f

            val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(220, 38, 38) }
            canvas.drawCircle(destX, destY - 7f, 7.5f, pinPaint)
            canvas.drawCircle(destX, destY - 7f, 3f, paintWhite)
        }

        val (bx, by) = latLonToGlobalPx(pos.lat, pos.lon, overviewZoom)
        val bikeRx = (bx - cx).toFloat()
        val bikeRy = (by - cy).toFloat()
        canvas.drawCircle(bikeRx, bikeRy, 8f, paintWhite)
        canvas.drawCircle(bikeRx, bikeRy, 6f, paintPuckArrow)
        canvas.restore()

        drawTopClockPill("TỔNG QUAN")
        drawLeftSpeedStack(speedKmh, speedLimitKmh)
        drawBottomGlassCard(maneuver)

        val baos = ByteArrayOutputStream(16384)
        frameBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos)
        val previewCopy = frameBitmap.copy(Bitmap.Config.ARGB_8888, false)
        return Pair(previewCopy, baos.toByteArray())
    }

    /**
     * Che do "Ve giua" (Follow heading-up) tran vien 320x240.
     */
    fun render(
        pos: LatLon,
        headingDeg: Float,
        speedKmh: Int,
        speedLimitKmh: Int?,
        route: RouteData?,
        maneuver: NextManeuver,
        userZoomScale: Float = 1.0f,
        darkMode: Boolean = false,
        jpegQuality: Int = 72
    ): Pair<Bitmap, ByteArray> {
        val bikeX = 160f
        val bikeY = 146f // Phia tren the kinh mo day, cho tam nhin phia truoc rong ~146px
        val (cx, cy) = latLonToGlobalPx(pos.lat, pos.lon)

        val autoBoost = if (maneuver.distanceMeters in 1..80) 1.35f else 1.0f
        val zoomScale = userZoomScale * autoBoost

        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), if (darkMode) paintBgDark else paintBgLight)

        // 1) Ban do Google Maps tran vien 100% (320x240)
        canvas.save()
        canvas.translate(bikeX, bikeY)
        canvas.scale(zoomScale, zoomScale)
        canvas.rotate(-headingDeg)

        val cxTile = floor(cx / TILE_SIZE).toInt()
        val cyTile = floor(cy / TILE_SIZE).toInt()
        val tilePaint = if (darkMode) paintDarkTile else null
        for (dx in -2..2) {
            for (dy in -2..2) {
                val tx = cxTile + dx
                val ty = cyTile + dy
                val bmp = getTileBitmap(ZOOM, tx, ty) ?: continue
                val px = (tx * TILE_SIZE - cx).toFloat()
                val py = (ty * TILE_SIZE - cy).toFloat()
                canvas.drawBitmap(bmp, px, py, tilePaint)
            }
        }

        // 2) Tuyen duong xanh duong
        // Ve cac nhanh tuyen thay the bang net xam nhat (giong Google Maps)
        for (alt in altRoutes) {
            if (alt === route || alt.coords.size < 2) continue
            val altPath = Path()
            val step = max(1, alt.coords.size / 180)
            var idx = 0
            while (idx < alt.coords.size) {
                val pt = alt.coords[idx]
                val (gx, gy) = latLonToGlobalPx(pt.lat, pt.lon, overviewZoom)
                val rx = (gx - cx).toFloat()
                val ry = (gy - cy).toFloat()
                if (idx == 0) altPath.moveTo(rx, ry) else altPath.lineTo(rx, ry)
                idx += step
            }
            val lastAlt = alt.coords.last()
            val (lx, ly) = latLonToGlobalPx(lastAlt.lat, lastAlt.lon, overviewZoom)
            altPath.lineTo((lx - cx).toFloat(), (ly - cy).toFloat())
            canvas.drawPath(altPath, paintAltRoute)
        }

        if (route != null && route.coords.size >= 2) {
            val path = Path()
            var started = false
            for (pt in route.coords) {
                val (gx, gy) = latLonToGlobalPx(pt.lat, pt.lon)
                val rx = (gx - cx).toFloat()
                val ry = (gy - cy).toFloat()
                if (abs(rx) > 650f && abs(ry) > 650f && started) continue
                if (!started) {
                    path.moveTo(rx, ry)
                    started = true
                } else {
                    path.lineTo(rx, ry)
                }
            }
            canvas.drawPath(path, paintRouteBorder)
            canvas.drawPath(path, paintRouteFill)
        }
        canvas.restore()

        // 3) Bieu tuong xe o giua phia tren the kinh mo
        canvas.drawCircle(bikeX, bikeY, 12f, paintWhite)
        canvas.drawCircle(bikeX, bikeY, 12f, paintPuckBorder)
        val puckPath = Path().apply {
            moveTo(bikeX, bikeY - 7.5f)
            lineTo(bikeX - 5.5f, bikeY + 5.5f)
            lineTo(bikeX, bikeY + 2.5f)
            lineTo(bikeX + 5.5f, bikeY + 5.5f)
            close()
        }
        canvas.drawPath(puckPath, paintPuckArrow)

        // 4) Cac widget noi phong cach anh mau
        drawTopClockPill(maneuver.etaText)
        drawLeftSpeedStack(speedKmh, speedLimitKmh)
        drawBottomGlassCard(maneuver)

        val baos = ByteArrayOutputStream(16384)
        frameBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos)
        val previewCopy = frameBitmap.copy(Bitmap.Config.ARGB_8888, false)
        return Pair(previewCopy, baos.toByteArray())
    }

    /**
     * Vien thuoc den mo tren cung: cham xanh + gio hien tai (+ ETA neu co).
     */
    private fun drawTopClockPill(extraText: String?) {
        val nowStr = timeFmt.format(Date())
        val label = if (!extraText.isNullOrBlank()) "$nowStr  •  ${extraText.take(18)}" else nowStr
        val textW = paintTopPillText.measureText(label)
        val pillW = textW + 28f
        val left = (WIDTH - pillW) / 2f
        val rect = RectF(left, 6f, left + pillW, 25f)
        canvas.drawRoundRect(rect, 10f, 10f, paintTopPill)
        canvas.drawCircle(left + 11f, 15.5f, 3.2f, paintGreenDot)
        canvas.drawText(label, left + 19f, 19.5f, paintTopPillText)
    }

    /**
     * Cum 2 vong tron xep doc ben trai: Bien gioi han toc do (do) + Toc do hien tai (xanh duong).
     */
    private fun drawLeftSpeedStack(speedKmh: Int, speedLimitKmh: Int?) {
        val cx = 28f
        // 1) Bien bao gioi han toc do (vong tron trang vien do)
        if (speedLimitKmh != null) {
            val ly = 104f
            canvas.drawCircle(cx, ly, 18.5f, paintWhite)
            canvas.drawCircle(cx, ly, 16.5f, paintLimitRing)
            canvas.drawText(speedLimitKmh.toString(), cx, ly + 5.5f, paintLimitNum)
        }

        // 2) Dong ho toc do tron xanh duong (doi do neu vuot toc do)
        val sy = 148f
        val overSpeed = speedLimitKmh != null && speedKmh > speedLimitKmh
        canvas.drawCircle(cx, sy, 19.5f, if (overSpeed) paintSpeedCircleWarn else paintSpeedCircle)
        canvas.drawCircle(cx, sy, 19.5f, paintSpeedCircleBorder)
        canvas.drawText(speedKmh.toString(), cx, sy + 2f, paintSpeedNum)
        canvas.drawText("km/h", cx, sy + 12.5f, paintSpeedUnit)
    }

    /**
     * The chi dan kinh mo den bo goc o day man hinh: mui ten trang + khoang cach + ten duong.
     */
    private fun drawBottomGlassCard(maneuver: NextManeuver) {
        val card = RectF(8f, 180f, WIDTH - 8f, HEIGHT - 6f)
        canvas.drawRoundRect(card, 14f, 14f, paintBottomGlass)
        canvas.drawRoundRect(card, 14f, 14f, paintBottomGlassBorder)

        if (maneuver.customIcon != null) {
            canvas.drawBitmap(maneuver.customIcon, 16f, 186f, null)
        } else {
            drawTurnArrow(maneuver.arrow, 16f, 185f)
        }

        val distStr = maneuver.distanceTextOverride ?: if (maneuver.distanceMeters >= 1000) {
            String.format("%.1f km", maneuver.distanceMeters / 1000.0)
        } else {
            "${maneuver.distanceMeters} m"
        }
        canvas.drawText(distStr.take(20), 66f, 205f, paintDistText)
        if (maneuver.streetName.isNotBlank()) {
            canvas.drawText(maneuver.streetName.take(28), 66f, 225f, paintStreetText)
        }
    }

    private fun drawTurnArrow(arrow: TurnArrow, ox: Float, oy: Float) {
        val p = Path()
        when (arrow) {
            TurnArrow.RIGHT, TurnArrow.SLIGHT_RIGHT -> {
                p.moveTo(ox + 12f, oy + 38f); p.lineTo(ox + 12f, oy + 16f); p.lineTo(ox + 30f, oy + 16f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(ox + 37f, oy + 16f); lineTo(ox + 26f, oy + 7f); lineTo(ox + 26f, oy + 25f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
            TurnArrow.LEFT, TurnArrow.SLIGHT_LEFT -> {
                p.moveTo(ox + 32f, oy + 38f); p.lineTo(ox + 32f, oy + 16f); p.lineTo(ox + 14f, oy + 16f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(ox + 7f, oy + 16f); lineTo(ox + 18f, oy + 7f); lineTo(ox + 18f, oy + 25f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
            TurnArrow.UTURN -> {
                p.moveTo(ox + 28f, oy + 38f); p.lineTo(ox + 28f, oy + 14f); p.lineTo(ox + 12f, oy + 14f); p.lineTo(ox + 12f, oy + 30f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(ox + 12f, oy + 37f); lineTo(ox + 5f, oy + 26f); lineTo(ox + 19f, oy + 26f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
            else -> {
                p.moveTo(ox + 21f, oy + 38f); p.lineTo(ox + 21f, oy + 13f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(ox + 21f, oy + 5f); lineTo(ox + 12f, oy + 17f); lineTo(ox + 30f, oy + 17f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
        }
    }
}
