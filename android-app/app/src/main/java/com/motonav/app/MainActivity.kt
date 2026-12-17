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
    private lateinit var btnOverview: Button
    private lateinit var btnCycleRoute: Button
    private lateinit var btnTheme: Button
    private lateinit var etDestination: EditText
    private lateinit var ivPreview: ImageView
    private lateinit var tvStats: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvConnBadge = findViewById(R.id.tvConnBadge)
        btnGMapSync = findViewById(R.id.btnGMapSync)
        btnOverview = findViewById(R.id.btnOverview)
        btnCycleRoute = findViewById(R.id.btnCycleRoute)
        btnTheme = findViewById(R.id.btnTheme)
        etDestination = findViewById(R.id.etDestination)
        ivPreview = findViewById(R.id.ivPreview)
        tvStats = findViewById(R.id.tvStats)

        // Bam vao badge BLE neu muon thu quet lai thu cong
        tvConnBadge.setOnClickListener {
            sendServiceAction(NavService.ACTION_AUTO_START)
        }

        btnGMapSync.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            Toast.makeText(this, "Hãy bật quyền cho MotoNav Google Maps Sync", Toast.LENGTH_LONG).show()
        }

        btnOverview.setOnClickListener { sendServiceAction(NavService.ACTION_TOGGLE_OVERVIEW) }
        btnCycleRoute.setOnClickListener { sendServiceAction(NavService.ACTION_CYCLE_ROUTE) }
        btnTheme.setOnClickListener { sendServiceAction(NavService.ACTION_TOGGLE_THEME) }
        findViewById<Button>(R.id.btnZoomOut).setOnClickListener { sendServiceAction(NavService.ACTION_ZOOM_OUT) }
        findViewById<Button>(R.id.btnZoomIn).setOnClickListener { sendServiceAction(NavService.ACTION_ZOOM_IN) }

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

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            sendServiceAction(NavService.ACTION_STOP)
            finish()
        }

        NavService.onUiUpdate = { runOnUiThread { refreshUi() } }

        if (ensurePermissionsAndStart()) {
            handleIncomingIntent(intent)
        }
        refreshUi()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001) {
            // Tu dong bat GPS + ket noi BLE ngay sau khi nguoi dung cap quyen
            sendServiceAction(NavService.ACTION_AUTO_START)
            handleIncomingIntent(intent)
        }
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
        Toast.makeText(this, "Đã nhận điểm đến từ Google Maps!", Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun refreshUi() {
        val hasNotifAccess = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        // Tu an nut cap quyen sau khi da bat de giao dien sach se
        btnGMapSync.visibility = if (hasNotifAccess) View.GONE else View.VISIBLE

        btnTheme.text = if (NavService.darkMode) "Đêm" else "Ngày"
        btnTheme.setBackgroundColor(Color.parseColor(if (NavService.darkMode) "#1E293B" else "#0284C7"))

        btnOverview.text = if (NavService.overviewMode) "Tổng quan" else "Về giữa"
        btnOverview.setBackgroundColor(Color.parseColor(if (NavService.overviewMode) "#7C3AED" else "#1E3A5F"))

        if (NavService.routeCount > 1) {
            btnCycleRoute.visibility = View.VISIBLE
            btnCycleRoute.text = "Tuyến ${NavService.routeIndex + 1}/${NavService.routeCount}"
        } else {
            btnCycleRoute.visibility = View.GONE
        }

        tvConnBadge.text = NavService.latestConnText
        tvConnBadge.setBackgroundColor(Color.parseColor(if (NavService.latestConnOk) "#0D4A35" else "#2B3644"))
        tvConnBadge.setTextColor(Color.parseColor(if (NavService.latestConnOk) "#6EF3C5" else "#9FB0C4"))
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

    private fun ensurePermissionsAndStart(): Boolean {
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
        return if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1001)
            false
        } else {
            // Tu dong bat GPS + ket noi BLE ngay khi mo app!
            sendServiceAction(NavService.ACTION_AUTO_START)
            true
        }
    }

    override fun onDestroy() {
        NavService.onUiUpdate = null
        super.onDestroy()
    }
}
