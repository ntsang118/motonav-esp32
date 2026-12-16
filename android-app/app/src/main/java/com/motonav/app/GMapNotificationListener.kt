package com.motonav.app

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlin.math.roundToInt

/**
 * Doc truc tiep thong bao dan duong cua Google Maps (com.google.android.apps.maps):
 * lay icon mui ten re that, khoang cach, ten duong va gio den (ETA).
 * Khi doi cung duong tren Google Maps, du lieu cap nhat tuc thi khong can Share lai.
 */
class GMapNotificationListener : NotificationListenerService() {

    companion object {
        const val GMAPS_PKG = "com.google.android.apps.maps"

        @Volatile var activeManeuver: NextManeuver? = null
        @Volatile var lastUpdateMs: Long = 0L
        var onGMapChanged: (() -> Unit)? = null

        private val DIST_REGEX = Regex("(\\d+(?:[.,]\\d+)?)\\s*(km|m)\\b", RegexOption.IGNORE_CASE)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            activeNotifications?.firstOrNull { it.packageName == GMAPS_PKG }?.let {
                parseNotification(it)
            }
        } catch (_: Exception) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != GMAPS_PKG) return
        parseNotification(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != GMAPS_PKG) return
        // Chi xoa neu la thong bao dan duong dang chay
        if (sbn.isOngoing || activeManeuver != null) {
            activeManeuver = null
            lastUpdateMs = System.currentTimeMillis()
            onGMapChanged?.invoke()
        }
    }

    private fun parseNotification(sbn: StatusBarNotification) {
        val notif = sbn.notification ?: return
        val extras = notif.extras ?: return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        // Bo qua cac thong bao quang cao/goi y khong phai dan duong
        if (title.isEmpty() && text.isEmpty()) return
        if (!sbn.isOngoing && DIST_REGEX.find("$title $text") == null) return

        val iconBitmap = extractLargeIcon(notif)
        val combined = "$title $text"
        val distMatch = DIST_REGEX.find(combined)
        val distMeters = parseDistanceMeters(distMatch)

        // Hien thi gon gang: neu co khoang cach ("40 m") thi dong 1 = "40 m", dong 2 = ten duong;
        // neu khong co khoang cach ("Huong ve So 3") thi dong 1 = tieu de, dong 2 = phu de/text.
        val topLine: String
        val bottomLine: String
        if (distMatch != null) {
            topLine = distMatch.value
            val cleanText = text.replace(distMatch.value, "").trim(' ', '·', '-', '–')
            val cleanTitle = title.replace(distMatch.value, "").trim(' ', '·', '-', '–')
            bottomLine = cleanText.ifEmpty { cleanTitle }.ifEmpty { "Đi thẳng" }
        } else {
            topLine = title.ifEmpty { "Đi thẳng" }.take(20)
            bottomLine = text.ifEmpty { "" }
        }

        val arrow = guessArrowFromText(combined)
        val eta = subText.takeIf { it.isNotBlank() }

        activeManeuver = NextManeuver(
            distanceMeters = distMeters,
            streetName = bottomLine,
            arrow = arrow,
            customIcon = iconBitmap,
            distanceTextOverride = topLine,
            etaText = eta,
            fromGoogleMaps = true
        )
        lastUpdateMs = System.currentTimeMillis()
        onGMapChanged?.invoke()
    }

    private fun parseDistanceMeters(m: MatchResult?): Int {
        if (m == null) return 0
        val num = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return 0
        val unit = m.groupValues[2].lowercase()
        return if (unit == "km") (num * 1000.0).roundToInt() else num.roundToInt()
    }

    private fun guessArrowFromText(s: String): TurnArrow {
        val t = s.lowercase()
        return when {
            t.contains("quay đầu") || t.contains("u-turn") -> TurnArrow.UTURN
            t.contains("rẽ phải") || t.contains("chếch phải") || t.contains("turn right") || t.contains("keep right") -> TurnArrow.RIGHT
            t.contains("rẽ trái") || t.contains("chếch trái") || t.contains("turn left") || t.contains("keep left") -> TurnArrow.LEFT
            t.contains("đến nơi") || t.contains("arrive") -> TurnArrow.ARRIVE
            else -> TurnArrow.STRAIGHT
        }
    }

    private fun extractLargeIcon(notif: Notification): Bitmap? {
        return try {
            val icon = notif.getLargeIcon() ?: return null
            val d = icon.loadDrawable(this) ?: return null
            drawableToBitmap(d)
        } catch (_: Exception) {
            null
        }
    }

    private fun drawableToBitmap(d: Drawable): Bitmap {
        if (d is BitmapDrawable && d.bitmap != null) {
            return Bitmap.createScaledBitmap(d.bitmap, 42, 42, true)
        }
        val bmp = Bitmap.createBitmap(42, 42, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, 42, 42)
        d.draw(c)
        return bmp
    }
}
