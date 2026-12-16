package com.motonav.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvConnBadge: TextView
    private lateinit var btnGMapSync: Button
    private lateinit var btnTheme: Button
    private lateinit var btnCompass: Button
    private lateinit var btnOverview: Button
    private lateinit var btnCycleRoute: Button
    private lateinit var etWifiIp: EditText
    private lateinit var etDestination: EditText
    private lateinit var ivPreview: ImageView
    private lateinit var tvStats: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvConnBadge = findViewById(R.id.tvConnBadge)
        btnGMapSync = findViewById(R.id.btnGMapSync)
        btnTheme = findViewById(R.id.btnTheme)
        btnCompass = findViewById(R.id.btnCompass)
        btnOverview = findViewById(R.id.btnOverview)
        btnCycleRoute = findViewById(R.id.btnCycleRoute)
        etWifiIp = findViewById(R.id.etWifiIp)
        etDestination = findViewById(R.id.etDestination)
        ivPreview = findViewById(R.id.ivPreview)
        tvStats = findViewById(R.id.tvStats)

        requestAllPermissions()

        btnGMapSync.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            Toast.makeText(this, "Hãy bật quyền cho MotoNav Google Maps Sync", Toast.LENGTH_LONG).show()
        }

        btnTheme.setOnClickListener {
            sendServiceAction(NavService.ACTION_TOGGLE_THEME)
        }

        btnCompass.setOnClickListener {
            sendServiceAction(NavService.ACTION_TOGGLE_COMPASS)
        }

        btnOverview.setOnClickListener {
            sendServiceAction(NavService.ACTION_TOGGLE_OVERVIEW)
        }

        btnCycleRoute.setOnClickListener {
            sendServiceAction(NavService.ACTION_CYCLE_ROUTE)
        }

        findViewById<Button>(R.id.btnZoomOut).setOnClickListener {
            sendServiceAction(NavService.ACTION_ZOOM_OUT)
        }

        findViewById<Button>(R.id.btnZoomIn).setOnClickListener {
            sendServiceAction(NavService.ACTION_ZOOM_IN)
        }

        findViewById<Button>(R.id.btnConnectBle).setOnClickListener {
            etWifiIp.visibility = View.GONE
            sendServiceAction(NavService.ACTION_CONNECT_BLE)
        }

        findViewById<Button>(R.id.btnConnectWifi).setOnClickListener {
            if (etWifiIp.visibility == View.GONE) {
                etWifiIp.visibility = View.VISIBLE
                Toast.makeText(this, "Nhập IP ESP32 rồi bấm lại nút Dùng WiFi TCP", Toast.LENGTH_SHORT).show()
            } else {
                sendServiceAction(NavService.ACTION_CONNECT_WIFI) {
                    putExtra(NavService.EXTRA_WIFI_IP, etWifiIp.text.toString())
                }
            }
        }

        findViewById<Button>(R.id.btnRoute).setOnClickListener {
            val dest = etDestination.text.toString().trim()
            if (dest.isEmpty()) {
                Toast.makeText(this, "Nhập địa điểm hoặc dán link Google Maps", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            sendServiceAction(NavService.ACTION_SET_DEST) {
                putExtra(NavService.EXTRA_DEST_TEXT, dest)
            }
        }

        findViewById<Button>(R.id.btnStartGps).setOnClickListener {
            sendServiceAction(NavService.ACTION_START_GPS)
        }

        findViewById<Button>(R.id.btnStartSim).setOnClickListener {
            sendServiceAction(NavService.ACTION_START_SIM)
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            sendServiceAction(NavService.ACTION_STOP)
        }

        NavService.onUiUpdate = {
            runOnUiThread { refreshUi() }
        }

        handleIncomingIntent(intent)
        refreshUi()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val sharedText = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return

        etDestination.setText(sharedText)
        sendServiceAction(NavService.ACTION_SET_DEST) {
            putExtra(NavService.EXTRA_DEST_TEXT, sharedText)
        }
        sendServiceAction(NavService.ACTION_START_GPS)
        Toast.makeText(this, "Đã nhận điểm đến từ Google Maps!", Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun refreshUi() {
        val hasNotifAccess = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        btnGMapSync.text = if (hasNotifAccess) "GMap Sync: ĐÃ BẬT" else "Bật đồng bộ GMap"
        btnGMapSync.setBackgroundColor(Color.parseColor(if (hasNotifAccess) "#0B6E4F" else "#B45309"))

        btnTheme.text = if (NavService.darkMode) "Nền: Đêm" else "Nền: Ngày"
        btnTheme.setBackgroundColor(Color.parseColor(if (NavService.darkMode) "#1E293B" else "#0284C7"))

        btnCompass.text = if (NavService.compassEnabled) "La bàn" else "GPS"
        btnCompass.setBackgroundColor(Color.parseColor(if (NavService.compassEnabled) "#1E3A5F" else "#334155"))

        btnOverview.text = if (NavService.overviewMode) "Tổng quan" else "Về giữa"
        btnOverview.setBackgroundColor(Color.parseColor(if (NavService.overviewMode) "#7C3AED" else "#1E3A5F"))

        btnCycleRoute.text = if (NavService.routeCount > 1) {
            "Tuyến ${NavService.routeIndex + 1}/${NavService.routeCount}"
        } else {
            "Tuyến 1"
        }
        btnCycleRoute.isEnabled = NavService.routeCount > 1

        tvConnBadge.text = NavService.latestConnText
        tvConnBadge.setBackgroundColor(if (NavService.latestConnOk) Color.parseColor("#0D4A35") else Color.parseColor("#2B3644"))
        tvConnBadge.setTextColor(if (NavService.latestConnOk) Color.parseColor("#6EF3C5") else Color.parseColor("#9FB0C4"))
        tvStats.text = NavService.latestStats
        NavService.latestPreview?.let { ivPreview.setImageBitmap(it) }
    }

    private fun sendServiceAction(action: String, extras: (Intent.() -> Unit)? = null) {
        val i = Intent(this, NavService::class.java).apply {
            this.action = action
            extras?.invoke(this)
        }
        ContextCompat.startForegroundService(this, i)
    }

    private fun requestAllPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1001)
        }
    }

    override fun onDestroy() {
        NavService.onUiUpdate = null
        super.onDestroy()
    }
}
