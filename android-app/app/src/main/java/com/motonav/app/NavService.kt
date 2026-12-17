package com.motonav.app

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlin.math.abs

/**
 * Foreground Service chay nen 100% ngay ca khi tat nut nguon man hinh dien thoai.
 * - Dong bo truc tiep mui ten/khoang cach/ten duong/ETA tu Google Maps.
 * - Lay toc do gioi han doan duong (maxspeed) tu OpenStreetMap.
 * - Mac dinh dung che do "Tui quan / GPS muot" (giong che do Ve giua khi chay xe cua Google Maps):
 *   tu xoay theo huong di chuyen GPS (ke ca khi di cham > 3m) va giu nguyen huong khi dung den do.
 */
class NavService : Service(), SensorEventListener {

    companion object {
        const val CHANNEL_ID = "motonav_channel"
        const val NOTIF_ID = 101

        const val ACTION_CONNECT_BLE = "CONNECT_BLE"
        const val ACTION_CONNECT_WIFI = "CONNECT_WIFI"
        const val ACTION_SET_DEST = "SET_DEST"
        const val ACTION_START_GPS = "START_GPS"
        const val ACTION_START_SIM = "START_SIM"
        const val ACTION_TOGGLE_COMPASS = "TOGGLE_COMPASS"
        const val ACTION_TOGGLE_OVERVIEW = "TOGGLE_OVERVIEW"
        const val ACTION_CYCLE_ROUTE = "CYCLE_ROUTE"
        const val ACTION_ZOOM_IN = "ZOOM_IN"
        const val ACTION_ZOOM_OUT = "ZOOM_OUT"
        const val ACTION_TOGGLE_THEME = "TOGGLE_THEME"
        const val ACTION_STOP = "STOP"

        const val EXTRA_WIFI_IP = "wifi_ip"
        const val EXTRA_DEST_TEXT = "dest_text"

        @Volatile var latestPreview: Bitmap? = null
        @Volatile var latestStats: String = "Trạng thái: Chờ"
        @Volatile var latestConnText: String = "Chưa kết nối"
        @Volatile var latestConnOk: Boolean = false
        // Mac dinh TAT la ban de bo dien thoai trong tui quan khong bi xoay bay; dung 100% GPS heading!
        @Volatile var compassEnabled: Boolean = false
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
    private val wifiSender = WifiSender()
    private val speedLimitProvider = SpeedLimitProvider()
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var useWifi = false
    @Volatile private var wifiIp = "192.168.4.1"

    @Volatile private var curPos: LatLon? = null
    @Volatile private var curHeading = 0f
    @Volatile private var curSpeedKmh = 0
    @Volatile private var destPos: LatLon? = null
    @Volatile private var allRoutes: List<RouteData> = emptyList()
    @Volatile private var activeRoute: RouteData? = null
    @Volatile private var mode = "Chờ"
    @Volatile private var isSimulating = false

    private var lastGpsFixForBearing: LatLon? = null
    private var lastSentPos: LatLon? = null
    private var lastSentHeading = -999f
    private var lastSentTime = 0L
    private var lastRerouteTime = 0L
    private var forceDirty = true

    private var renderJob: Job? = null
    private var simJob: Job? = null
    private var locationManager: LocationManager? = null
    private var sensorManager: SensorManager? = null
    private val rotMatrix = FloatArray(9)
    private val orientAngles = FloatArray(3)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        renderer = MapRenderer(this)
        bleSender = BleSender(
            context = this,
            onStatusChange = { ok, text ->
                latestConnOk = ok
                latestConnText = text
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
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager

        GMapNotificationListener.onGMapChanged = {
            forceNextFrame()
        }

        // Lay ngay vi tri hien tai khi service khoi tao (khong dung vi tri mac dinh Cho Ben Thanh)
        seedLastKnownLocation()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification("MotoNav đang sẵn sàng"))

        when (intent?.action) {
            ACTION_CONNECT_BLE -> {
                useWifi = false
                wifiSender.close()
                bleSender.startScanAndConnect()
                // Tu dong bat GPS ngay khi ket noi BLE de hien dung ban do vi tri hien tai tuc thi
                if (!isSimulating) startGps()
                ensureRenderLoop()
            }
            ACTION_CONNECT_WIFI -> {
                useWifi = true
                wifiIp = intent.getStringExtra(EXTRA_WIFI_IP)?.trim().orEmpty().ifEmpty { "192.168.4.1" }
                bleSender.close()
                scope.launch {
                    latestConnOk = false
                    latestConnText = "Đang nối WiFi $wifiIp..."
                    onUiUpdate?.invoke()
                    val ok = wifiSender.connect(wifiIp)
                    latestConnOk = ok
                    latestConnText = if (ok) "WiFi OK ($wifiIp)" else "Lỗi WiFi ($wifiIp)"
                    onUiUpdate?.invoke()
                }
                ensureRenderLoop()
            }
            ACTION_TOGGLE_COMPASS -> {
                compassEnabled = !compassEnabled
                if (compassEnabled && !isSimulating) startCompass() else stopCompass()
                onUiUpdate?.invoke()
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
                if (!isSimulating) startGps()
                scope.launch {
                    seedLastKnownLocation()
                    var waitTries = 0
                    while (curPos == null && waitTries < 10) {
                        delay(400)
                        seedLastKnownLocation()
                        waitTries++
                    }
                    val origin = curPos
                    if (origin == null) {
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
                    updateStats("Đang tính các tuyến tới ${resolved.label}...")
                    val routes = Router.fetchRoutes(origin, resolved)
                    if (routes.isNotEmpty()) {
                        allRoutes = routes
                        routeIndex = 0
                        routeCount = routes.size
                        activeRoute = routes[0]
                        forceNextFrame()
                        val km = String.format("%.1f km", routes[0].distanceMeters / 1000.0)
                        updateNotification("Đang dẫn tới ${routes[0].destinationLabel} ($km)")
                        updateStats("Đã tìm thấy ${routes.size} tuyến tới ${routes[0].destinationLabel} ($km)")
                    } else {
                        updateStats("Lỗi tính đường tới ${resolved.label}")
                    }
                }
            }
            ACTION_START_GPS -> {
                stopSim()
                startGps()
                if (compassEnabled) startCompass() else stopCompass()
                ensureRenderLoop()
            }
            ACTION_START_SIM -> {
                stopGps()
                stopCompass()
                startSim()
                ensureRenderLoop()
            }
            ACTION_STOP -> {
                stopGps()
                stopCompass()
                stopSim()
                renderJob?.cancel()
                bleSender.close()
                wifiSender.close()
                if (wakeLock?.isHeld == true) wakeLock?.release()
                mode = "Đã dừng"
                latestConnOk = false
                latestConnText = "Đã ngắt"
                updateStats("Đã dừng dẫn đường")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun startCompass() {
        val sm = sensorManager ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return
        sm.unregisterListener(this)
        sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    private fun stopCompass() {
        try { sensorManager?.unregisterListener(this) } catch (_: Exception) {}
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        if (!compassEnabled || isSimulating) return
        if (curSpeedKmh >= 6) return

        SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
        SensorManager.getOrientation(rotMatrix, orientAngles)
        val azimuthDeg = ((Math.toDegrees(orientAngles[0].toDouble()) + 360.0) % 360.0).toFloat()
        curHeading = smoothAngle(curHeading, azimuthDeg, 0.25f)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun smoothAngle(current: Float, target: Float, alpha: Float): Float {
        val diff = (target - current + 540f) % 360f - 180f
        if (abs(diff) < 1.5f) return current
        return (current + diff * alpha + 360f) % 360f
    }

    private fun angleDiff(a: Float, b: Float): Float {
        return abs((a - b + 540f) % 360f - 180f)
    }

    @SuppressLint("MissingPermission")
    private fun seedLastKnownLocation() {
        val lm = locationManager ?: return
        try {
            val candidates = listOfNotNull(
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER),
                lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER),
                lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
            )
            val best = candidates.maxByOrNull { it.time }
            if (best != null) {
                curPos = LatLon(best.latitude, best.longitude)
                forceNextFrame()
            }
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        isSimulating = false
        mode = "GPS + Google Maps"
        if (wakeLock?.isHeld == false) wakeLock?.acquire(6 * 60 * 60 * 1000L)
        val lm = locationManager ?: return
        try {
            seedLastKnownLocation()
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, locListener, Looper.getMainLooper())
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 5f, locListener, Looper.getMainLooper())
            }
        } catch (e: Exception) {
            updateStats("Thiếu quyền GPS: ${e.message}")
        }
        updateNotification("Đang chạy GPS + Đồng bộ Google Maps")
    }

    private fun stopGps() {
        try { locationManager?.removeUpdates(locListener) } catch (_: Exception) {}
    }

    private val locListener = LocationListener { loc -> updateLocation(loc) }

    private fun updateLocation(loc: Location) {
        val newPos = LatLon(loc.latitude, loc.longitude)
        curPos = newPos
        val kmh = (loc.speed * 3.6f).toInt()
        curSpeedKmh = kmh

        // 1) Tinh huong di chuyen GPS (chuan che do "Ve giua" khi bo tui quan)
        if (loc.hasBearing() && kmh >= 4) {
            curHeading = smoothAngle(curHeading, loc.bearing, 0.5f)
            lastGpsFixForBearing = newPos
        } else {
            // Khi di cham (< 4 km/h): chi cap nhat huong neu thuc su dich chuyen >= 3.5m
            // (con dung den do thi GIU NGUYEN huong cu, khong bi xoay loan theo tui quan)
            val prevFix = lastGpsFixForBearing
            if (prevFix == null) {
                lastGpsFixForBearing = newPos
            } else if (Router.haversineM(prevFix.lat, prevFix.lon, newPos.lat, newPos.lon) >= 3.5) {
                val b = Router.bearingDeg(prevFix.lat, prevFix.lon, newPos.lat, newPos.lon)
                curHeading = smoothAngle(curHeading, b, 0.5f)
                lastGpsFixForBearing = newPos
            }
        }

        // 2) Cap nhat toc do gioi han doan duong (chay ngam, khong chan UI)
        if (speedLimitProvider.shouldQuery(newPos)) {
            scope.launch {
                speedLimitProvider.refreshBlocking(newPos)
                forceNextFrame()
            }
        }

        // 3) Auto Re-route khi xe re sang nhanh khac (> 50m) - bat ca khi dang dong bo Google Maps
        val rt = activeRoute
        val dst = destPos
        val now = System.currentTimeMillis()
        if (rt != null && dst != null && now - lastRerouteTime > 12_000L) {
            val offDist = Router.distanceToRouteMeters(newPos, rt)
            if (offDist > 50.0) {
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

    private fun startSim() {
        isSimulating = true
        mode = "Mô phỏng"
        if (wakeLock?.isHeld == false) wakeLock?.acquire(60 * 60 * 1000L)
        simJob?.cancel()
        simJob = scope.launch {
            val startPos = curPos ?: LatLon(10.77250, 106.69805)
            curPos = startPos
            if (activeRoute == null) {
                val demoDest = LatLon(10.77175, 106.70540, "Phố đi bộ Nguyễn Huệ")
                destPos = demoDest
                activeRoute = Router.fetchRoute(startPos, demoDest)
            }
            var idx = 0
            while (isActive) {
                val coords = activeRoute?.coords
                if (coords != null && coords.size >= 2) {
                    val p0 = coords[idx % (coords.size - 1)]
                    val p1 = coords[(idx + 1) % coords.size]
                    curPos = p0
                    curHeading = Router.bearingDeg(p0.lat, p0.lon, p1.lat, p1.lon)
                    curSpeedKmh = 35
                    if (speedLimitProvider.shouldQuery(p0)) {
                        launch { speedLimitProvider.refreshBlocking(p0) }
                    }
                    idx++
                }
                delay(700)
            }
        }
    }

    private fun stopSim() {
        isSimulating = false
        simJob?.cancel()
        simJob = null
    }

    private fun forceNextFrame() {
        forceDirty = true
    }

    private fun shouldSendNow(): Boolean {
        val pos = curPos ?: return false
        val now = System.currentTimeMillis()
        val minInterval = if (useWifi) 180L else 550L
        if (now - lastSentTime < minInterval) return false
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
                    // Dong nhat 100% voi Google Maps: khi Google Maps dang dan duong, an vet OSRM o che do Ve giua
                    // de khong bi 1 ben chi re trai, 1 ben ve di thang. (Che do Tong quan van hien vet tong the.)
                    val routeForFollow = if (gmap != null) null else activeRoute
                    val maneuver = gmap ?: Router.nextManeuver(pos, activeRoute)
                    val limit = speedLimitProvider.currentLimitKmh

                    val (preview, jpg) = if (overviewMode) {
                        renderer.renderOverview(pos, curSpeedKmh, limit, activeRoute, maneuver, darkMode, altRoutes = allRoutes)
                    } else {
                        renderer.render(pos, curHeading, curSpeedKmh, limit, routeForFollow, maneuver, userZoomScale, darkMode)
                    }
                    latestPreview = preview

                    val sent = if (useWifi) {
                        if (!wifiSender.isConnected()) wifiSender.connect(wifiIp)
                        wifiSender.sendJpeg(jpg)
                    } else {
                        bleSender.sendJpeg(jpg)
                    }

                    lastSentPos = pos
                    lastSentHeading = curHeading
                    lastSentTime = System.currentTimeMillis()

                    val sourceStr = if (gmap != null) "Google Maps (Tự đồng bộ)" else (
                            activeRoute?.let { "${it.destinationLabel} (${String.format("%.1f", it.distanceMeters / 1000.0)} km)" }
                                ?: "Bản đồ quanh xe"
                            )
                    val sendStr = if (sent) "Đã gửi" else "Chờ ESP32"
                    val limitStr = limit?.let { "$it km/h" } ?: "--"
                    val headMode = if (overviewMode) "Tổng hành trình" else if (compassEnabled) "Về giữa (La bàn)" else "Về giữa (GPS)"
                    updateStats(
                        "Chế độ: $mode • $headMode\n" +
                                "Nguồn: $sourceStr\n" +
                                "Tốc độ: $curSpeedKmh km/h (Giới hạn: $limitStr)\n" +
                                "Khung: ${String.format("%.1f", jpg.size / 1024.0)} KB ($sendStr) • Hướng: ${curHeading.toInt()}°\n" +
                                "Chỉ dẫn: ${maneuver.distanceTextOverride ?: "${maneuver.distanceMeters}m"} • ${maneuver.streetName}"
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
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(ch)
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
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        GMapNotificationListener.onGMapChanged = null
        stopGps()
        stopCompass()
        stopSim()
        renderJob?.cancel()
        bleSender.close()
        wifiSender.close()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        scope.cancel()
        super.onDestroy()
    }
}
