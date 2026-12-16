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
 * Ve ban do OpenStreetMap that 240x320 xoay heading-up + Auto-Zoom gan nga re
 * + thanh chi dan xanh la kieu Google Maps, xuat JPEG ~10-18 KB.
 */
class MapRenderer(context: Context) {

    companion object {
        const val WIDTH = 240
        const val HEIGHT = 320
        const val BAR_H = 56
        const val TILE_SIZE = 256
        const val ZOOM = 17
    }

    private val tileDir = File(context.cacheDir, "osm_tiles").apply { mkdirs() }
    private val memCache = object : LruCache<String, Bitmap>(64) {}

    private val frameBitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(frameBitmap)

    private val paintBg = Paint().apply { color = Color.rgb(27, 34, 44) }
    private val paintRouteBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(25, 103, 210)
        style = Paint.Style.STROKE
        strokeWidth = 12f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintRouteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(66, 133, 244)
        style = Paint.Style.STROKE
        strokeWidth = 8f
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
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintDistText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 22f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val paintStreetText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(215, 245, 230)
        textSize = 14f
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
    private val paintSpeedStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(150, 150, 150)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val paintSpeedNum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(18, 18, 18)
        textSize = 20f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val paintSpeedUnit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(90, 90, 90)
        textSize = 11f
    }

    private fun latLonToGlobalPx(lat: Double, lon: Double, z: Int = ZOOM): Pair<Double, Double> {
        val latRad = Math.toRadians(lat)
        val n = 2.0.pow(z)
        val x = (lon + 180.0) / 360.0 * n * TILE_SIZE
        val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n * TILE_SIZE
        return Pair(x, y)
    }

    private fun getTileBitmap(tx: Int, ty: Int): Bitmap? {
        val key = "${ZOOM}_${tx}_${ty}"
        memCache.get(key)?.let { return it }

        val file = File(tileDir, "$key.png")
        if (file.exists()) {
            BitmapFactory.decodeFile(file.absolutePath)?.let { bmp ->
                memCache.put(key, bmp)
                return bmp
            }
        }

        return try {
            val url = "https://tile.openstreetmap.org/$ZOOM/$tx/$ty.png"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "MotoNavAndroid/1.0")
            }
            val bytes = conn.inputStream.readBytes()
            conn.disconnect()
            FileOutputStream(file).use { it.write(bytes) }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { bmp ->
                memCache.put(key, bmp)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun render(
        pos: LatLon,
        headingDeg: Float,
        speedKmh: Int,
        route: RouteData?,
        maneuver: NextManeuver,
        jpegQuality: Int = 66
    ): Pair<Bitmap, ByteArray> {
        val bikeX = 120f
        val bikeY = 248f
        val (cx, cy) = latLonToGlobalPx(pos.lat, pos.lon)

        // Auto-Zoom: phong to 1.35x khi gan nga re (< 80m)
        val zoomScale = if (maneuver.distanceMeters in 1..80) 1.35f else 1.0f

        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), paintBg)

        // 1) Ban do nen OSM xoay heading-up
        canvas.save()
        canvas.clipRect(0, BAR_H, WIDTH, HEIGHT)
        canvas.translate(bikeX, bikeY)
        canvas.scale(zoomScale, zoomScale)
        canvas.rotate(-headingDeg)

        val cxTile = floor(cx / TILE_SIZE).toInt()
        val cyTile = floor(cy / TILE_SIZE).toInt()
        for (dx in -1..1) {
            for (dy in -2..1) {
                val tx = cxTile + dx
                val ty = cyTile + dy
                val bmp = getTileBitmap(tx, ty) ?: continue
                val px = (tx * TILE_SIZE - cx).toFloat()
                val py = (ty * TILE_SIZE - cy).toFloat()
                canvas.drawBitmap(bmp, px, py, null)
            }
        }

        // 2) Tuyen duong xanh kieu Google Maps
        if (route != null && route.coords.size >= 2) {
            val path = Path()
            var started = false
            for (pt in route.coords) {
                val (gx, gy) = latLonToGlobalPx(pt.lat, pt.lon)
                val rx = (gx - cx).toFloat()
                val ry = (gy - cy).toFloat()
                // Bo qua diem qua xa de ve nhanh
                if (abs(rx) > 600f && abs(ry) > 600f && started) continue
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

        // 3) Thanh chi dan xanh la phia tren
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), BAR_H.toFloat(), paintBar)
        if (maneuver.customIcon != null) {
            // Ve dung icon mui ten that tu Google Maps (vong xuyen, nga ba, re trai/phai...)
            canvas.drawBitmap(maneuver.customIcon, 10f, 7f, null)
        } else {
            drawTurnArrow(maneuver.arrow)
        }

        val distStr = maneuver.distanceTextOverride ?: if (maneuver.distanceMeters >= 1000) {
            String.format("%.1f km", maneuver.distanceMeters / 1000.0)
        } else {
            "${maneuver.distanceMeters} m"
        }
        canvas.drawText(distStr, 60f, 25f, paintDistText)
        canvas.drawText(maneuver.streetName.take(22), 60f, 46f, paintStreetText)

        // Hien thi ETA goc duoi phai neu co tu Google Maps
        if (!maneuver.etaText.isNullOrBlank()) {
            val etaRect = RectF(108f, 282f, 234f, 312f)
            canvas.drawRoundRect(etaRect, 8f, 8f, paintSpeedBg)
            canvas.drawRoundRect(etaRect, 8f, 8f, paintSpeedStroke)
            canvas.drawText(maneuver.etaText.take(18), 115f, 302f, paintSpeedUnit)
        }

        // 4) Bieu tuong xe
        canvas.drawCircle(bikeX, bikeY, 13f, paintWhite)
        canvas.drawCircle(bikeX, bikeY, 13f, paintPuckBorder)
        val puckPath = Path().apply {
            moveTo(bikeX, bikeY - 8f)
            lineTo(bikeX - 6f, bikeY + 6f)
            lineTo(bikeX, bikeY + 3f)
            lineTo(bikeX + 6f, bikeY + 6f)
            close()
        }
        canvas.drawPath(puckPath, paintPuckArrow)

        // 5) Hop toc do goc duoi trai
        val speedRect = RectF(8f, 276f, 72f, 312f)
        canvas.drawRoundRect(speedRect, 8f, 8f, paintSpeedBg)
        canvas.drawRoundRect(speedRect, 8f, 8f, paintSpeedStroke)
        canvas.drawText(speedKmh.toString(), 15f, 301f, paintSpeedNum)
        canvas.drawText("km", 46f, 301f, paintSpeedUnit)

        val baos = ByteArrayOutputStream(16384)
        frameBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos)
        val previewCopy = frameBitmap.copy(Bitmap.Config.ARGB_8888, false)
        return Pair(previewCopy, baos.toByteArray())
    }

    private fun drawTurnArrow(arrow: TurnArrow) {
        val p = Path()
        when (arrow) {
            TurnArrow.RIGHT, TurnArrow.SLIGHT_RIGHT -> {
                p.moveTo(22f, 44f); p.lineTo(22f, 22f); p.lineTo(42f, 22f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(48f, 22f); lineTo(36f, 12f); lineTo(36f, 32f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
            TurnArrow.LEFT, TurnArrow.SLIGHT_LEFT -> {
                p.moveTo(42f, 44f); p.lineTo(42f, 22f); p.lineTo(22f, 22f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(16f, 22f); lineTo(28f, 12f); lineTo(28f, 32f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
            TurnArrow.UTURN -> {
                p.moveTo(38f, 44f); p.lineTo(38f, 18f); p.lineTo(22f, 18f); p.lineTo(22f, 34f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(22f, 42f); lineTo(14f, 30f); lineTo(30f, 30f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
            else -> {
                p.moveTo(32f, 44f); p.lineTo(32f, 16f)
                canvas.drawPath(p, paintArrowStroke)
                val head = Path().apply {
                    moveTo(32f, 8f); lineTo(22f, 20f); lineTo(42f, 20f); close()
                }
                canvas.drawPath(head, paintWhite)
            }
        }
    }
}
