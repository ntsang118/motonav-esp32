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
 * Foreground Service chay nen 100% ngay ca khi tat nut nguon man hinh dien thoai.
 * Tu lay GPS, Auto Re-route khi di lac, ve ban do 240x320 va gui sang ESP32 qua BLE/WiFi.
 */
class NavService : Service() {

    companion object {
        const val CHANNEL_ID = "motonav_channel"
        const val NOTIF_ID = 101

        const val ACTION_CONNECT_BLE = "CONNECT_BLE"
        const val ACTION_CONNECT_WIFI = "CONNECT_WIFI"
        const val ACTION_SET_DEST = "SET_DEST"
        const val ACTION_START_GPS = "START_GPS"
        const val ACTION_START_SIM = "START_SIM"
        const val ACTION_STOP = "STOP"

        const val EXTRA_WIFI_IP = "wifi_ip"
        const val EXTRA_DEST_TEXT = "dest_text"

        // Live state cho MainActivity hien thi preview
        @Volatile var latestPreview: Bitmap? = null
        @Volatile var latestStats: String = "Trạng thái: Chờ"
        @Volatile var latestConnText: String = "Chưa kết nối"
        @Volatile var latestConnOk: Boolean = false
        var onUiUpdate: (() -> Unit)? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var renderer: MapRenderer
    private lateinit var bleSender: BleSender
    private val wifiSender = WifiSender()
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var useWifi = false
    @Volatile private var wifiIp = "192.168.4.1"

    @Volatile private var curPos = LatLon(10.77250, 106.69805)
    @Volatile private var curHeading = 45f
    @Volatile private var curSpeedKmh = 0
    @Volatile private var destPos: LatLon? = null
    @Volatile private var activeRoute: RouteData? = null
    @Volatile private var mode = "Chờ"

    private var lastSentPos: LatLon? = null
    private var lastSentHeading = -999f
    private var lastSentTime = 0L
    private var lastRerouteTime = 0L

    private var renderJob: Job? = null
    private var simJob: Job? = null
    private var locationManager: LocationManager? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        renderer = MapRenderer(this)
        bleSender = BleSender(this) { ok, text ->
            latestConnOk = ok
            latestConnText = text
            onUiUpdate?.invoke()
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MotoNav::NavWakeLock")
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification("MotoNav đang sẵn sàng"))

        when (intent?.action) {
            ACTION_CONNECT_BLE -> {
                useWifi = false
                wifiSender.close()
                bleSender.startScanAndConnect()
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
            ACTION_SET_DEST -> {
                val destText = intent.getStringExtra(EXTRA_DEST_TEXT).orEmpty()
                scope.launch {
                    updateStats("Đang tìm điểm đến...")
                    val resolved = GoogleMapsLinkParser.resolveDestination(destText)
                    if (resolved == null) {
                        updateStats("Không tìm thấy địa điểm: $destText")
                        return@launch
                    }
                    destPos = resolved
                    updateStats("Đang tính đường tới ${resolved.label}...")
                    val route = Router.fetchRoute(curPos, resolved)
                    if (route != null) {
                        activeRoute = route
                        forceNextFrame()
                        val km = String.format("%.1f km", route.distanceMeters / 1000.0)
                        updateNotification("Đang dẫn tới ${route.destinationLabel} ($km)")
                        updateStats("Tuyến: ${route.destinationLabel} ($km)")
                    } else {
                        updateStats("Lỗi tính đường tới ${resolved.label}")
                    }
                }
            }
            ACTION_START_GPS -> {
                stopSim()
                startGps()
                ensureRenderLoop()
            }
            ACTION_START_SIM -> {
                stopGps()
                startSim()
                ensureRenderLoop()
            }
            ACTION_STOP -> {
                stopGps()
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

    @SuppressLint("MissingPermission")
    private fun startGps() {
        mode = "GPS thật (chạy nền)"
        if (wakeLock?.isHeld == false) wakeLock?.acquire(6 * 60 * 60 * 1000L)
        val lm = locationManager ?: return
        try {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { updateLocation(it) }
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, locListener, Looper.getMainLooper())
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 5f, locListener, Looper.getMainLooper())
            }
        } catch (e: Exception) {
            updateStats("Thiếu quyền GPS: ${e.message}")
        }
        updateNotification("Đang dẫn đường GPS (có thể tắt màn hình)")
    }

    private fun stopGps() {
        try { locationManager?.removeUpdates(locListener) } catch (_: Exception) {}
    }

    private val locListener = LocationListener { loc -> updateLocation(loc) }

    private fun updateLocation(loc: Location) {
        curPos = LatLon(loc.latitude, loc.longitude)
        val kmh = (loc.speed * 3.6f).toInt()
        curSpeedKmh = kmh
        if (loc.hasBearing() && kmh >= 3) {
            curHeading = loc.bearing
        }

        // Auto Re-route neu lech khoi tuyen > 40m
        val rt = activeRoute
        val dst = destPos
        val now = System.currentTimeMillis()
        if (rt != null && dst != null && now - lastRerouteTime > 12_000L) {
            val offDist = Router.distanceToRouteMeters(curPos, rt)
            if (offDist > 40.0) {
                lastRerouteTime = now
                scope.launch {
                    updateStats("Lệch tuyến (${offDist.toInt()}m), đang tính lại đường...")
                    Router.fetchRoute(curPos, dst)?.let { newRt ->
                        activeRoute = newRt
                        forceNextFrame()
                    }
                }
            }
        }
    }

    private fun startSim() {
        mode = "Mô phỏng"
        if (wakeLock?.isHeld == false) wakeLock?.acquire(60 * 60 * 1000L)
        simJob?.cancel()
        simJob = scope.launch {
            if (activeRoute == null) {
                val demoDest = LatLon(10.77175, 106.70540, "Phố đi bộ Nguyễn Huệ")
                destPos = demoDest
                activeRoute = Router.fetchRoute(curPos, demoDest)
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
                    idx++
                }
                delay(700)
            }
        }
    }

    private fun stopSim() {
        simJob?.cancel()
        simJob = null
    }

    private fun forceNextFrame() {
        lastSentPos = null
        lastSentTime = 0L
    }

    private fun shouldSendNow(): Boolean {
        val now = System.currentTimeMillis()
        val minInterval = if (useWifi) 200L else 650L
        if (now - lastSentTime < minInterval) return false

        // Tiet kiem pin: chi gui khi xe di chuyen > 2m, xoay > 5 do, hoac nhip 2.5s
        val prev = lastSentPos ?: return true
        val moved = Router.haversineM(prev.lat, prev.lon, curPos.lat, curPos.lon)
        val turned = abs(curHeading - lastSentHeading)
        return moved > 2.0 || turned > 5f || (now - lastSentTime > 2500L)
    }

    private fun ensureRenderLoop() {
        if (renderJob?.isActive == true) return
        renderJob = scope.launch {
            while (isActive) {
                if (shouldSendNow()) {
                    val pos = curPos
                    val rt = activeRoute
                    val maneuver = Router.nextManeuver(pos, rt)
                    val (preview, jpg) = renderer.render(pos, curHeading, curSpeedKmh, rt, maneuver)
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

                    val routeStr = rt?.let {
                        "${it.destinationLabel} (${String.format("%.1f", it.distanceMeters / 1000.0)} km)"
                    } ?: "Chưa chọn"
                    val sendStr = if (sent) "Đã gửi" else "Chờ ESP32"
                    updateStats(
                        "Chế độ: $mode\n" +
                                "Tốc độ: $curSpeedKmh km/h\n" +
                                "Khung: ${String.format("%.1f", jpg.size / 1024.0)} KB ($sendStr)\n" +
                                "Rẽ: ${maneuver.distanceMeters}m • ${maneuver.streetName}\n" +
                                "Tuyến: $routeStr"
                    )
                }
                delay(150)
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
        stopGps()
        stopSim()
        renderJob?.cancel()
        bleSender.close()
        wifiSender.close()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        scope.cancel()
        super.onDestroy()
    }
}
