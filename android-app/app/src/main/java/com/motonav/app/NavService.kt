package com.motonav.app

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlin.math.abs

/**
 * Foreground Service toi gian chay nen 100% khi tat man hinh dien thoai:
 * - Tu dong ket noi BLE MotoNav + tu ket noi lai neu tat/bat khoa xe.
 * - Tu dong bat GPS ngay khi mo app (lay ngay vi tri hien tai, huong GPS muot chuan bo tui quan).
 * - Tu dong dong bo 100% mui ten / khoang cach / ten duong / ETA tu Google Maps.
 * - Tu dong lay toc do gioi han doan duong (maxspeed) va canh bao khi vuot toc do.
 */
class NavService : Service() {

    companion object {
        const val CHANNEL_ID = "motonav_channel"
        const val NOTIF_ID = 101

        const val ACTION_AUTO_START = "AUTO_START"
        const val ACTION_SET_DEST = "SET_DEST"
        const val ACTION_TOGGLE_OVERVIEW = "TOGGLE_OVERVIEW"
        const val ACTION_CYCLE_ROUTE = "CYCLE_ROUTE"
        const val ACTION_ZOOM_IN = "ZOOM_IN"
        const val ACTION_ZOOM_OUT = "ZOOM_OUT"
        const val ACTION_TOGGLE_THEME = "TOGGLE_THEME"
        const val ACTION_STOP = "STOP"

        const val EXTRA_DEST_TEXT = "dest_text"

        @Volatile var latestPreview: Bitmap? = null
        @Volatile var latestStats: String = "Đang lấy vị trí GPS và tìm ESP32..."
        @Volatile var latestConnText: String = "Đang tìm ESP32..."
        @Volatile var latestConnOk: Boolean = false
        @Volatile var overviewMode: Boolean = false
        @Volatile var darkMode: Boolean = false
        @Volatile var userZoomScale: Float = 1.0f
        @Volatile var routeCount: Int = 0
        @Volatile var routeIndex: Int = 0
        var onUiUpdate: (() -> Unit)? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var renderer: MapRenderer
    private lateinit var bleSender: BleSender
    private val speedLimitProvider = SpeedLimitProvider()
    private var wakeLock: PowerManager.WakeLock? = null
    private var locationManager: LocationManager? = null

    @Volatile private var curPos: LatLon? = null
    @Volatile private var curHeading = 0f
    @Volatile private var curSpeedKmh = 0
    @Volatile private var destPos: LatLon? = null
    @Volatile private var allRoutes: List<RouteData> = emptyList()
    @Volatile private var activeRoute: RouteData? = null

    private var gpsStarted = false
    private var lastGpsFixForBearing: LatLon? = null
    private var lastSentPos: LatLon? = null
    private var lastSentHeading = -999f
    private var lastSentTime = 0L
    private var lastRerouteTime = 0L
    private var forceDirty = true
    private var renderJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        renderer = MapRenderer(this)
        bleSender = BleSender(
            context = this,
            onStatusChange = { ok, text ->
                latestConnOk = ok
                latestConnText = text
                if (ok) forceNextFrame()
                onUiUpdate?.invoke()
            },
            onRemoteCommand = { cmd ->
                if (cmd == BleSender.CMD_TOGGLE_OVERVIEW) {
                    overviewMode = !overviewMode
                    forceNextFrame()
                    onUiUpdate?.invoke()
                }
            }
        )
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MotoNav::NavWakeLock")
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        GMapNotificationListener.onGMapChanged = { forceNextFrame() }
        seedLastKnownLocation()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification("MotoNav đang chạy nền"))

        when (intent?.action) {
            ACTION_AUTO_START, null -> {
                startGpsIfNeeded()
                if (!bleSender.isReady()) bleSender.startScanAndConnect()
                ensureRenderLoop()
            }
            ACTION_TOGGLE_OVERVIEW -> {
                overviewMode = !overviewMode
                forceNextFrame()
                onUiUpdate?.invoke()
            }
            ACTION_CYCLE_ROUTE -> {
                if (allRoutes.size > 1) {
                    routeIndex = (routeIndex + 1) % allRoutes.size
                    activeRoute = allRoutes[routeIndex]
                    forceNextFrame()
                    onUiUpdate?.invoke()
                }
            }
            ACTION_ZOOM_IN -> {
                userZoomScale = (userZoomScale + 0.15f).coerceIn(0.65f, 1.75f)
                forceNextFrame()
                onUiUpdate?.invoke()
            }
            ACTION_ZOOM_OUT -> {
                userZoomScale = (userZoomScale - 0.15f).coerceIn(0.65f, 1.75f)
                forceNextFrame()
                onUiUpdate?.invoke()
            }
            ACTION_TOGGLE_THEME -> {
                darkMode = !darkMode
                forceNextFrame()
                onUiUpdate?.invoke()
            }
            ACTION_SET_DEST -> {
                val destText = intent.getStringExtra(EXTRA_DEST_TEXT).orEmpty()
                startGpsIfNeeded()
                if (!bleSender.isReady()) bleSender.startScanAndConnect()
                ensureRenderLoop()
                scope.launch {
                    seedLastKnownLocation()
                    var tries = 0
                    while (curPos == null && tries < 10) {
                        delay(400)
                        seedLastKnownLocation()
                        tries++
                    }
                    val origin = curPos ?: run {
                        updateStats("Chưa có tín hiệu GPS, hãy bật Vị trí rồi thử lại!")
                        return@launch
                    }
                    updateStats("Đang tìm điểm đến...")
                    val resolved = GoogleMapsLinkParser.resolveDestination(destText, origin)
                    if (resolved == null) {
                        updateStats("Không tìm thấy địa điểm: $destText")
                        return@launch
                    }
                    destPos = resolved
                    updateStats("Đang tính đường tới ${resolved.label}...")
                    val routes = Router.fetchRoutes(origin, resolved)
                    if (routes.isNotEmpty()) {
                        allRoutes = routes
                        routeIndex = 0
                        routeCount = routes.size
                        activeRoute = routes[0]
                        forceNextFrame()
                        val km = String.format("%.1f km", routes[0].distanceMeters / 1000.0)
                        updateNotification("Đang dẫn tới ${routes[0].destinationLabel} ($km)")
                        updateStats("Đã chọn tuyến tới ${routes[0].destinationLabel} ($km)")
                    } else {
                        updateStats("Lỗi tính đường tới ${resolved.label}")
                    }
                }
            }
            ACTION_STOP -> {
                stopGps()
                renderJob?.cancel()
                bleSender.close()
                if (wakeLock?.isHeld == true) wakeLock?.release()
                latestConnOk = false
                latestConnText = "Đã ngắt"
                updateStats("Đã dừng dẫn đường")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun seedLastKnownLocation() {
        val lm = locationManager ?: return
        try {
            val best = listOfNotNull(
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER),
                lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER),
                lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
            ).maxByOrNull { it.time }
            if (best != null && curPos == null) {
                curPos = LatLon(best.latitude, best.longitude)
                forceNextFrame()
            }
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun startGpsIfNeeded() {
        if (gpsStarted) return
        val lm = locationManager ?: return
        if (wakeLock?.isHeld == false) wakeLock?.acquire(6 * 60 * 60 * 1000L)
        try {
            seedLastKnownLocation()
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, locListener, Looper.getMainLooper())
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 5f, locListener, Looper.getMainLooper())
            }
            gpsStarted = true
        } catch (e: Exception) {
            updateStats("Thiếu quyền GPS: ${e.message}")
        }
    }

    private fun stopGps() {
        gpsStarted = false
        try { locationManager?.removeUpdates(locListener) } catch (_: Exception) {}
    }

    private val locListener = LocationListener { loc -> updateLocation(loc) }

    private fun smoothAngle(current: Float, target: Float, alpha: Float): Float {
        val diff = (target - current + 540f) % 360f - 180f
        if (abs(diff) < 1.5f) return current
        return (current + diff * alpha + 360f) % 360f
    }

    private fun angleDiff(a: Float, b: Float): Float = abs((a - b + 540f) % 360f - 180f)

    private fun updateLocation(loc: Location) {
        val newPos = LatLon(loc.latitude, loc.longitude)
        curPos = newPos
        val kmh = (loc.speed * 3.6f).toInt()
        curSpeedKmh = kmh

        // Huong di chuyen GPS muot (chuan bo tui quan, dung den do giu nguyen huong cu)
        if (loc.hasBearing() && kmh >= 4) {
            curHeading = smoothAngle(curHeading, loc.bearing, 0.5f)
            lastGpsFixForBearing = newPos
        } else {
            val prevFix = lastGpsFixForBearing
            if (prevFix == null) {
                lastGpsFixForBearing = newPos
            } else if (Router.haversineM(prevFix.lat, prevFix.lon, newPos.lat, newPos.lon) >= 3.5) {
                val b = Router.bearingDeg(prevFix.lat, prevFix.lon, newPos.lat, newPos.lon)
                curHeading = smoothAngle(curHeading, b, 0.5f)
                lastGpsFixForBearing = newPos
            }
        }

        // Toc do gioi han doan duong (chay ngam)
        if (speedLimitProvider.shouldQuery(newPos)) {
            scope.launch {
                speedLimitProvider.refreshBlocking(newPos)
                forceNextFrame()
            }
        }

        // Auto Re-route khi xe re sang nhanh khac (> 50m)
        val rt = activeRoute
        val dst = destPos
        val now = System.currentTimeMillis()
        if (rt != null && dst != null && now - lastRerouteTime > 12_000L) {
            if (Router.distanceToRouteMeters(newPos, rt) > 50.0) {
                lastRerouteTime = now
                scope.launch {
                    val newRoutes = Router.fetchRoutes(newPos, dst)
                    if (newRoutes.isNotEmpty()) {
                        allRoutes = newRoutes
                        routeIndex = 0
                        routeCount = newRoutes.size
                        activeRoute = newRoutes[0]
                        forceNextFrame()
                    }
                }
            }
        }
    }

    private fun forceNextFrame() {
        forceDirty = true
    }

    private fun shouldSendNow(): Boolean {
        val pos = curPos ?: return false
        val now = System.currentTimeMillis()
        if (now - lastSentTime < 550L) return false
        if (forceDirty) return true

        val prev = lastSentPos ?: return true
        val moved = Router.haversineM(prev.lat, prev.lon, pos.lat, pos.lon)
        val turned = angleDiff(curHeading, lastSentHeading)
        return moved > 2.0 || turned > 4f || (now - lastSentTime > 2500L)
    }

    private fun ensureRenderLoop() {
        if (renderJob?.isActive == true) return
        renderJob = scope.launch {
            while (isActive) {
                if (shouldSendNow()) {
                    val pos = curPos ?: continue
                    forceDirty = false
                    val gmap = GMapNotificationListener.activeManeuver
                    // Dong nhat 100% voi Google Maps khi dang chay Google Maps
                    val routeForFollow = if (gmap != null) null else activeRoute
                    val maneuver = gmap ?: Router.nextManeuver(pos, activeRoute)
                    val limit = speedLimitProvider.currentLimitKmh

                    val (preview, jpg) = if (overviewMode) {
                        renderer.renderOverview(pos, curSpeedKmh, limit, activeRoute, maneuver, darkMode, altRoutes = allRoutes)
                    } else {
                        renderer.render(pos, curHeading, curSpeedKmh, limit, routeForFollow, maneuver, userZoomScale, darkMode)
                    }
                    latestPreview = preview
                    val sent = bleSender.sendJpeg(jpg)

                    lastSentPos = pos
                    lastSentHeading = curHeading
                    lastSentTime = System.currentTimeMillis()

                    val sourceStr = if (gmap != null) "Google Maps (Đồng bộ)" else (
                            activeRoute?.let { "${it.destinationLabel} (${String.format("%.1f", it.distanceMeters / 1000.0)} km)" }
                                ?: "Bản đồ quanh xe"
                            )
                    val limitStr = limit?.let { "$it km/h" } ?: "--"
                    val sendStr = if (sent) "Đã gửi" else "Đang chờ ESP32"
                    updateStats(
                        "Nguồn: $sourceStr\n" +
                                "Tốc độ: $curSpeedKmh km/h • Giới hạn: $limitStr • ${String.format("%.1f", jpg.size / 1024.0)} KB ($sendStr)"
                    )
                }
                delay(120)
            }
        }
    }

    private fun updateStats(text: String) {
        latestStats = text
        onUiUpdate?.invoke()
    }

    private fun createNotificationChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "MotoNav Dẫn Đường", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MotoNav đang dẫn đường")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        GMapNotificationListener.onGMapChanged = null
        stopGps()
        renderJob?.cancel()
        bleSender.close()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        scope.cancel()
        super.onDestroy()
    }
}
