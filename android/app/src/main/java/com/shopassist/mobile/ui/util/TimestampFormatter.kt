package com.shopassist.mobile.ui.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object TimestampFormatter {

    private val IST_TIME_ZONE: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")
    private val UTC_TIME_ZONE: TimeZone = TimeZone.getTimeZone("UTC")

    fun parseIsoToDate(isoString: String?): Date? {
        if (isoString.isNullOrBlank() || isoString.equals("null", ignoreCase = true)) {
            return null
        }
        var raw = isoString.trim()
        // Normalize space separator to 'T'
        if (raw.length > 10 && raw[10] == ' ') {
            raw = raw.substring(0, 10) + "T" + raw.substring(11)
        }
        // Strip fractional seconds (.123456)
        raw = raw.replace(Regex("\\.\\d+"), "")

        // Handle explicit timezone suffix
        val tzRegex = Regex("([+-]\\d{2}):(\\d{2})$")
        val hasZ = raw.endsWith("Z", ignoreCase = true)
        val hasOffset = tzRegex.containsMatchIn(raw) || Regex("[+-]\\d{4}$").containsMatchIn(raw)

        if (hasZ) {
            raw = raw.dropLast(1) + "+0000"
        } else if (tzRegex.containsMatchIn(raw)) {
            raw = raw.replace(tzRegex, "$1$2")
        }

        return try {
            if (hasZ || hasOffset) {
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).apply {
                    isLenient = false
                }.parse(raw)
            } else if (raw.contains("T")) {
                // Backend emits naive ISO timestamps in UTC
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                    timeZone = UTC_TIME_ZONE
                    isLenient = false
                }.parse(raw)
            } else {
                SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                    timeZone = UTC_TIME_ZONE
                    isLenient = false
                }.parse(raw)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun formatToIst(isoString: String?): String? {
        if (isoString.isNullOrBlank() || isoString.equals("null", ignoreCase = true)) {
            return null
        }
        val date = parseIsoToDate(isoString) ?: return null
        val sdf = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US).apply {
            timeZone = IST_TIME_ZONE
        }
        return "${sdf.format(date)} IST"
    }
}
