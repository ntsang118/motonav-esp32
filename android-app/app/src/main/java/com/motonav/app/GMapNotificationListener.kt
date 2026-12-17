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
 * Doc truc tiep TOAN BO thong tin dan duong tu thong bao Google Maps (com.google.android.apps.maps):
 * - Icon mui ten re that (getLargeIcon)
 * - Khoang cach toi nga re (EXTRA_TITLE / EXTRA_TEXT)
 * - Ten duong / chi dan chi tiet (EXTRA_TEXT / EXTRA_BIG_TEXT)
 * - Thoi gian con lai, quang duong con lai, gio den ETA (EXTRA_SUB_TEXT)
 * Theo doi dung `sbn.key` de khong bi thong bao phu xoa nham du lieu dan duong!
 */
class GMapNotificationListener : NotificationListenerService() {

    companion object {
        const val GMAPS_PKG = "com.google.android.apps.maps"

        @Volatile var activeManeuver: NextManeuver? = null
        @Volatile var activeNotifKey: String? = null
        @Volatile var lastUpdateMs: Long = 0L
        var onGMapChanged: (() -> Unit)? = null

        private val DIST_REGEX = Regex("(\\d+(?:[.,]\\d+)?)\\s*(km|m)\\b", RegexOption.IGNORE_CASE)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            activeNotifications
                ?.filter { it.packageName == GMAPS_PKG && it.isOngoing }
                ?.forEach { parseNotification(it) }
        } catch (_: Exception) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != GMAPS_PKG) return
        parseNotification(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != GMAPS_PKG) return
        // Chi xoa khi dung thong bao dan duong dang theo doi bi dong (khong bi thong bao phu xoa nham)
        if (sbn.key == activeNotifKey || (activeNotifKey == null && sbn.isOngoing)) {
            activeNotifKey = null
            activeManeuver = null
            lastUpdateMs = System.currentTimeMillis()
            onGMapChanged?.invoke()
        }
    }

    private fun parseNotification(sbn: StatusBarNotification) {
        val notif = sbn.notification ?: return
        val extras = notif.extras ?: return

        // Chi lay thong bao dang dan duong lien tuc (isOngoing) de tranh bat nham quang cao/goi y
        if (!sbn.isOngoing) return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        val bodyText = if (bigText.length > text.length) bigText else text
        if (title.isEmpty() && bodyText.isEmpty()) return

        val iconBitmap = extractLargeIcon(notif)
        val combined = "$title $bodyText"
        val distMatch = DIST_REGEX.find(title) ?: DIST_REGEX.find(bodyText)
        val distMeters = parseDistanceMeters(distMatch)

        val topLine: String
        val bottomLine: String
        if (distMatch != null) {
            topLine = distMatch.value
            val cleanBody = bodyText.replace(distMatch.value, "").trim(' ', '·', '-', '–', '\n')
            val cleanTitle = title.replace(distMatch.value, "").trim(' ', '·', '-', '–', '\n')
            bottomLine = cleanBody.ifEmpty { cleanTitle }.ifEmpty { "Đi thẳng" }
        } else {
            topLine = title.ifEmpty { bodyText }.lines().first().take(22)
            bottomLine = if (bodyText.isNotEmpty() && bodyText != title) {
                bodyText.lines().first().take(28)
            } else {
                ""
            }
        }

        val arrow = guessArrowFromText(combined)
        // Tan dung toan bo thong tin thoi gian + quang duong con lai + gio den tu subText (VD: "15 phut · 4,2 km · 19:50")
        val eta = subText.replace("\n", " · ").trim().takeIf { it.isNotBlank() }

        activeNotifKey = sbn.key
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
