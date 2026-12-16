package com.motonav.app

import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

class WifiSender {
    private var socket: Socket? = null
    private var out: OutputStream? = null

    fun connect(host: String, port: Int = 8080): Boolean {
        close()
        return try {
            val s = Socket()
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), 4000)
            s.soTimeout = 3000
            socket = s
            out = s.getOutputStream()
            true
        } catch (_: Exception) {
            close()
            false
        }
    }

    fun isConnected(): Boolean = socket?.isConnected == true && socket?.isClosed == false

    fun sendJpeg(jpg: ByteArray): Boolean {
        val s = socket ?: return false
        val o = out ?: return false
        return try {
            val hdr = byteArrayOf(
                'M'.code.toByte(),
                'N'.code.toByte(),
                (jpg.size and 0xFF).toByte(),
                ((jpg.size ushr 8) and 0xFF).toByte(),
                ((jpg.size ushr 16) and 0xFF).toByte(),
                ((jpg.size ushr 24) and 0xFF).toByte()
            )
            o.write(hdr)
            o.write(jpg)
            o.flush()
            s.getInputStream().read() >= 0
        } catch (_: Exception) {
            close()
            false
        }
    }

    fun close() {
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        out = null
    }
}
