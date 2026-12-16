package com.motonav.app

import android.content.Context
import android.graphics.*
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.*

/**
 * Ve ban do OpenStreetMap that MAN HINH NGANG 320x240 xoay heading-up + Auto-Zoom gan nga re
 * + thanh chi dan xanh la Google Maps + bien bao toc do gioi han (canh bao do khi vuot toc do).
 */
class MapRenderer(context: Context) {

    companion object {
        const val WIDTH = 320
        const val HEIGHT = 240
        const val BAR_H = 50
        const val TILE_SIZE = 256
        const val ZOOM = 16 // Rong gap doi zoom 17 (~300m phia truoc), phu hop chay xe may
    }

    private val tileDir = File(context.cacheDir, "map_tiles_v3").apply { mkdirs() }
    private val memCache = object : LruCache<String, Bitmap>(64) {}

    private val frameBitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(frameBitmap)

    // Bo loc chuyen tile Google Maps sang che do Dem (xanh than giong Google Maps Dark Mode)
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

    private val paintBgDark = Paint().apply { color = Color.rgb(22, 30, 42) }
    private val paintBgLight = Paint().apply { color = Color.rgb(232, 236, 240) }
    private val paintRouteBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(2, 132, 199)
        style = Paint.Style.STROKE
        strokeWidth = 11f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintRouteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(56, 189, 248)
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintBar = Paint().apply { color = Color.rgb(11, 110, 79) }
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
        color = Color.rgb(215, 245, 230)
        textSize = 14f
    }
    private val paintEtaBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(8, 82, 58)
        style = Paint.Style.FILL
    }
    private val paintEtaText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(225, 250, 238)
        textSize = 12f
        textAlign = Paint.Align.RIGHT
    }
    private val paintPuckBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(66, 133, 244)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val paintPuckArrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(26, 115, 232)
        style = Paint.Style.FILL
    }
    private val paintSpeedBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val paintSpeedWarnBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(211, 47, 47)
        style = Paint.Style.FILL
    }
    private val paintSpeedStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(130, 130, 130)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val paintSpeedNum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(18, 18, 18)
        textSize = 19f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val paintSpeedNumWarn = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 19f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val paintSpeedUnit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(90, 90, 90)
        textSize = 10f
        textAlign = Paint.Align.CENTER
    }
    private val paintSpeedUnitWarn = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 225, 225)
        textSize = 10f
        textAlign = Paint.Align.CENTER
    }
    private val paintLimitRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(211, 47, 47)
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
    }
    private val paintLimitNum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(18, 18, 18)
        textSize = 16f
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
            // Tile Google Maps tieng Viet chinh chu (lyrs=m: ban do duong bo, hl=vi: tieng Viet)
            "https://mt$serverIdx.google.com/vt/lyrs=m&x=$wrappedTx&y=$ty&z=$z&hl=vi",
            // Du phong ESRI World Street Map (khong can API key)
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/$z/$ty/$wrappedTx"
        )

        for (url in urls) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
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
     * Ve che do "Tong hanh trinh" (Overview): thu phong vua khit toan tuyen (huong Bac len tren),
     * ve ghin do diem dich + vi tri xe hien tai. Neu chua co tuyen thi thu nho zoom 13 quanh xe.
     */
    fun renderOverview(
        pos: LatLon,
        speedKmh: Int,
        speedLimitKmh: Int?,
        route: RouteData?,
        maneuver: NextManeuver,
        darkMode: Boolean = true,
        jpegQuality: Int = 70
    ): Pair<Bitmap, ByteArray> {
        val mapH = HEIGHT - BAR_H
        val centerScreenX = WIDTH / 2f
        val centerScreenY = BAR_H + mapH / 2f

        var overviewZoom = 13
        var centerLat = pos.lat
        var centerLon = pos.lon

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

            // Chon zoom lon nhat (15..6) sao cho toan tuyen nam gon trong 320x190 voi le 28px
            overviewZoom = 6
            for (z in 15 downTo 6) {
                val (x1, y1) = latLonToGlobalPx(maxLat, minLon, z)
                val (x2, y2) = latLonToGlobalPx(minLat, maxLon, z)
                if (abs(x2 - x1) <= (WIDTH - 56) && abs(y2 - y1) <= (mapH - 44)) {
                    overviewZoom = z
                    break
                }
            }
        }

        val (cx, cy) = latLonToGlobalPx(centerLat, centerLon, overviewZoom)
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), if (darkMode) paintBgDark else paintBgLight)

        // 1) Ban do nen huong Bac len tren
        canvas.save()
        canvas.clipRect(0, BAR_H, WIDTH, HEIGHT)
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

        // 2) Ve toan bo tuyen duong xanh + ghim do diem dich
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
            paintRouteBorder.strokeWidth = 12f
            paintRouteFill.strokeWidth = 8f

            // Ghim do diem dich
            val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(220, 38, 38) }
            canvas.drawCircle(destX, destY - 8f, 8f, pinPaint)
            canvas.drawCircle(destX, destY - 8f, 3.2f, paintWhite)
        }

        // 3) Cham xanh vi tri xe hien tai
        val (bx, by) = latLonToGlobalPx(pos.lat, pos.lon, overviewZoom)
        val bikeRx = (bx - cx).toFloat()
        val bikeRy = (by - cy).toFloat()
        canvas.drawCircle(bikeRx, bikeRy, 8f, paintWhite)
        canvas.drawCircle(bikeRx, bikeRy, 6f, paintPuckArrow)
        canvas.restore()

        // 4) Thanh chi dan tren cung + nhan "TONG QUAN"
        drawTopBar(maneuver, badgeOverride = "TỔNG QUAN")
        drawSpeedCluster(speedKmh, speedLimitKmh)

        val baos = ByteArrayOutputStream(16384)
        frameBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos)
        val previewCopy = frameBitmap.copy(Bitmap.Config.ARGB_8888, false)
        return Pair(previewCopy, baos.toByteArray())
    }

    fun render(
        pos: LatLon,
        headingDeg: Float,
        speedKmh: Int,
        speedLimitKmh: Int?,
        route: RouteData?,
        maneuver: NextManeuver,
        userZoomScale: Float = 1.0f,
        darkMode: Boolean = true,
        jpegQuality: Int = 70
    ): Pair<Bitmap, ByteArray> {
        val bikeX = 160f
        val bikeY = 186f
        val (cx, cy) = latLonToGlobalPx(pos.lat, pos.lon)

        // Auto-Zoom: phong to 1.35x khi gan nga re (< 80m), ket hop muc zoom nguoi dung chon
        val autoBoost = if (maneuver.distanceMeters in 1..80) 1.35f else 1.0f
        val zoomScale = userZoomScale * autoBoost

        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), if (darkMode) paintBgDark else paintBgLight)

        // 1) Ban do nen xoay heading-up (man ngang rong 320x190)
        canvas.save()
        canvas.clipRect(0, BAR_H, WIDTH, HEIGHT)
        canvas.translate(bikeX, bikeY)
        canvas.scale(zoomScale, zoomScale)
        canvas.rotate(-headingDeg)

        val cxTile = floor(cx / TILE_SIZE).toInt()
        val cyTile = floor(cy / TILE_SIZE).toInt()
        val tilePaint = if (darkMode) paintDarkTile else null
        for (dx in -2..2) {
            for (dy in -2..1) {
                val tx = cxTile + dx
                val ty = cyTile + dy
                val bmp = getTileBitmap(ZOOM, tx, ty) ?: continue
                val px = (tx * TILE_SIZE - cx).toFloat()
                val py = (ty * TILE_SIZE - cy).toFloat()
                canvas.drawBitmap(bmp, px, py, tilePaint)
            }
        }

        // 2) Tuyen duong xanh kieu Google Maps (neu khong dang dong bo Google Maps)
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

        // 3) Thanh chi dan xanh la phia tren (320x50)
        drawTopBar(maneuver, badgeOverride = null)

        // 4) Bieu tuong xe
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

        // 5) Cum toc do + Bien bao gioi han toc do
        drawSpeedCluster(speedKmh, speedLimitKmh)

        val baos = ByteArrayOutputStream(16384)
        frameBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos)
        val previewCopy = frameBitmap.copy(Bitmap.Config.ARGB_8888, false)
        return Pair(previewCopy, baos.toByteArray())
    }

    private fun drawTopBar(maneuver: NextManeuver, badgeOverride: String?) {
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), BAR_H.toFloat(), paintBar)
        if (maneuver.customIcon != null) {
            canvas.drawBitmap(maneuver.customIcon, 8f, 4f, null)
        } else {
            drawTurnArrow(maneuver.arrow)
        }

        val distStr = maneuver.distanceTextOverride ?: if (maneuver.distanceMeters >= 1000) {
            String.format("%.1f km", maneuver.distanceMeters / 1000.0)
        } else {
            "${maneuver.distanceMeters} m"
        }
        canvas.drawText(distStr, 58f, 23f, paintDistText)
        canvas.drawText(maneuver.streetName.take(30), 58f, 42f, paintStreetText)

        val rightText = badgeOverride ?: maneuver.etaText?.take(18)
        if (!rightText.isNullOrBlank()) {
            val w = paintEtaText.measureText(rightText) + 12f
            val r = RectF(WIDTH - w - 6f, 6f, WIDTH - 6f, 24f)
            canvas.drawRoundRect(r, 6f, 6f, paintEtaBg)
            canvas.drawText(rightText, WIDTH - 12f, 19f, paintEtaText)
        }
    }

    private fun drawSpeedCluster(speedKmh: Int, speedLimitKmh: Int?) {
        val overSpeed = speedLimitKmh != null && speedKmh > speedLimitKmh
        val speedRect = RectF(8f, 192f, 58f, 232f)
        canvas.drawRoundRect(speedRect, 8f, 8f, if (overSpeed) paintSpeedWarnBg else paintSpeedBg)
        canvas.drawRoundRect(speedRect, 8f, 8f, paintSpeedStroke)
        canvas.drawText(speedKmh.toString(), 33f, 214f, if (overSpeed) paintSpeedNumWarn else paintSpeedNum)
        canvas.drawText("km/h", 33f, 227f, if (overSpeed) paintSpeedUnitWarn else paintSpeedUnit)

        if (speedLimitKmh != null) {
            val lx = 84f
            val ly = 212f
            canvas.drawCircle(lx, ly, 19f, paintWhite)
            canvas.drawCircle(lx, ly, 17f, paintLimitRing)
            canvas.drawText(speedLimitKmh.toString(), lx, ly + 6f, paintLimitNum)
        }
    }

    private fun drawTurnArrow(arrow: TurnArrow) {
        val p = Path()
        when (arrow) {
            TurnArrow.RIGHT, TurnArrow.SLIGHT_RIGHT -> {
                p.moveTo(20f, 40f); p.lineTo(20f, 20f); p.lineTo(38f, 20f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(45f, 20f); lineTo(34f, 11f); lineTo(34f, 29f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
            TurnArrow.LEFT, TurnArrow.SLIGHT_LEFT -> {
                p.moveTo(40f, 40f); p.lineTo(40f, 20f); p.lineTo(22f, 20f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(15f, 20f); lineTo(26f, 11f); lineTo(26f, 29f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
            TurnArrow.UTURN -> {
                p.moveTo(36f, 40f); p.lineTo(36f, 16f); p.lineTo(20f, 16f); p.lineTo(20f, 32f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(20f, 39f); lineTo(13f, 28f); lineTo(27f, 28f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
            else -> {
                p.moveTo(29f, 40f); p.lineTo(29f, 15f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(29f, 7f); lineTo(20f, 19f); lineTo(38f, 19f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
        }
    }
}
