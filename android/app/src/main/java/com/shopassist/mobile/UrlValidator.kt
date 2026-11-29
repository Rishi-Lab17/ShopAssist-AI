package com.shopassist.mobile

import java.net.URI

object UrlValidator {

    fun isValidHttpUrl(url: String?): Boolean {
        return normalizeUrl(url) != null
    }

    fun normalizeUrl(input: String?): String? {
        if (input.isNullOrBlank()) return null
        var trimmed = input.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed = "http://$trimmed"
        }
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host
            if ((scheme == "http" || scheme == "https") && !host.isNullOrBlank()) {
                trimmed
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    fun isLocalOrPrivateHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val h = host.lowercase()
        return h == "localhost" ||
                h == "127.0.0.1" ||
                h == "10.0.2.2" ||
                h.startsWith("192.168.") ||
                h.startsWith("10.") ||
                h.startsWith("172.16.") ||
                h.startsWith("172.17.") ||
                h.startsWith("172.18.") ||
                h.startsWith("172.19.") ||
                h.startsWith("172.2") ||
                h.startsWith("172.30.") ||
                h.startsWith("172.31.")
    }
}
