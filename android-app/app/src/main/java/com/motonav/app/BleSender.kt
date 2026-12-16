package com.motonav.app

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@SuppressLint("MissingPermission")
class BleSender(
    private val context: Context,
    private val onStatusChange: (connected: Boolean, text: String) -> Unit,
    private val onRemoteCommand: (cmd: Int) -> Unit = {}
) {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("7a1f0001-5d3c-4b6e-9a2e-3f0c1d2b4a50")
        val RX_CHAR_UUID: UUID = UUID.fromString("7a1f0002-5d3c-4b6e-9a2e-3f0c1d2b4a50")
        val TX_CHAR_UUID: UUID = UUID.fromString("7a1f0003-5d3c-4b6e-9a2e-3f0c1d2b4a50")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val CMD_TOGGLE_OVERVIEW = 0x20
    }

    private val adapter: BluetoothAdapter? by lazy {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    }

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var rxChar: BluetoothGattCharacteristic? = null
    @Volatile private var chunkPayloadSize = 180
    @Volatile private var isConnected = false
    @Volatile private var scanning = false
    @Volatile private var autoReconnect = false
    @Volatile private var ackLatch: CountDownLatch? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val reconnectRunnable = Runnable {
        if (autoReconnect && !isConnected && !scanning) {
            startScanAndConnect()
        }
    }

    fun isReady(): Boolean = isConnected && rxChar != null

    fun startScanAndConnect() {
        autoReconnect = true
        mainHandler.removeCallbacks(reconnectRunnable)
        val bt = adapter
        if (bt == null || !bt.isEnabled) {
            onStatusChange(false, "Hãy bật Bluetooth")
            return
        }
        if (scanning) return
        val scanner = bt.bluetoothLeScanner ?: run {
            onStatusChange(false, "Không có BLE scanner")
            return
        }

        scanning = true
        onStatusChange(false, "Đang quét MotoNav...")
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(listOf(filter), settings, scanCallback)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            stopScan()
            onStatusChange(false, "Đang kết nối ${device.name ?: "MotoNav"}...")
            gatt?.close()
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            onStatusChange(false, "Lỗi quét BLE ($errorCode)")
        }
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                g.requestMtu(512)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                isConnected = false
                rxChar = null
                ackLatch?.countDown()
                if (autoReconnect) {
                    onStatusChange(false, "Mất BLE, đang tự nối lại...")
                    mainHandler.removeCallbacks(reconnectRunnable)
                    mainHandler.postDelayed(reconnectRunnable, 3500L)
                } else {
                    onStatusChange(false, "BLE đã ngắt kết nối")
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            // 3 byte ATT header + 1 byte loai goi (0x11)
            chunkPayloadSize = (mtu - 4).coerceIn(16, 480)
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(SERVICE_UUID) ?: run {
                onStatusChange(false, "Không thấy Service MotoNav")
                return
            }
            rxChar = svc.getCharacteristic(RX_CHAR_UUID)
            val txChar = svc.getCharacteristic(TX_CHAR_UUID)
            if (txChar != null) {
                g.setCharacteristicNotification(txChar, true)
                val cccd = txChar.getDescriptor(CCCD_UUID)
                if (cccd != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        g.writeDescriptor(cccd)
                    }
                }
            }
            isConnected = rxChar != null
            onStatusChange(isConnected, if (isConnected) "BLE OK (chunk $chunkPayloadSize B)" else "Thiếu RX char")
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (c.uuid == TX_CHAR_UUID) {
                @Suppress("DEPRECATION")
                handleTxBytes(c.value)
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == TX_CHAR_UUID) {
                handleTxBytes(value)
            }
        }

        private fun handleTxBytes(value: ByteArray?) {
            val b = value?.firstOrNull()?.toInt()?.and(0xFF) ?: return
            if (b == 0x06 || b == 0x15) {
                ackLatch?.countDown()
            } else {
                onRemoteCommand(b)
            }
        }
    }

    private fun writePacket(data: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = rxChar ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) ==
                    BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            c.value = data
            @Suppress("DEPRECATION")
            g.writeCharacteristic(c)
        }
    }

    /**
     * Gui 1 khung hinh JPEG sang ESP32 (blocking tren background thread).
     */
    fun sendJpeg(jpg: ByteArray): Boolean {
        if (!isReady() || jpg.isEmpty() || jpg.size > 46 * 1024) return false

        // 1) Goi START [0x10, len LE]
        val hdr = byteArrayOf(
            0x10,
            (jpg.size and 0xFF).toByte(),
            ((jpg.size ushr 8) and 0xFF).toByte(),
            ((jpg.size ushr 16) and 0xFF).toByte(),
            ((jpg.size ushr 24) and 0xFF).toByte()
        )
        if (!writePacket(hdr)) return false
        Thread.sleep(6)

        val latch = CountDownLatch(1)
        ackLatch = latch

        // 2) Goi cac manh DATA [0x11, payload...]
        var off = 0
        val step = chunkPayloadSize
        while (off < jpg.size && isReady()) {
            val n = minOf(step, jpg.size - off)
            val pkt = ByteArray(1 + n)
            pkt[0] = 0x11
            System.arraycopy(jpg, off, pkt, 1, n)
            var retries = 0
            while (!writePacket(pkt) && retries < 5) {
                Thread.sleep(5)
                retries++
            }
            off += n
            Thread.sleep(6) // Giu nhip on dinh cho stack BLE
        }

        // Cho ESP32 giai ma + gui ACK 0x06 (toi da 1.5s)
        latch.await(1500, TimeUnit.MILLISECONDS)
        ackLatch = null
        return true
    }

    fun close() {
        autoReconnect = false
        mainHandler.removeCallbacks(reconnectRunnable)
        stopScan()
        isConnected = false
        rxChar = null
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
    }
}
