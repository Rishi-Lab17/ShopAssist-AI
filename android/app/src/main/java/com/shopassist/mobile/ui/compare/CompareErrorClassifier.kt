package com.shopassist.mobile.ui.compare

import com.shopassist.mobile.data.api.ApiHttpException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

data class CompareErrorUi(
    val title: String,
    val message: String,
    val statusText: String
)

object CompareErrorClassifier {

    fun classify(
        error: Throwable,
        serverUrl: String,
        isEmulator: Boolean
    ): CompareErrorUi {
        val msg = error.message?.takeIf { it.isNotBlank() } ?: "Failed to connect to backend"

        if (msg.contains("10.0.2.2") && !isEmulator) {
            return CompareErrorUi(
                title = "Physical Device Server Setup",
                message = "The app is attempting to connect to 10.0.2.2 which only works inside an Android Emulator.\n\nTap Settings below to select your PC's Wi-Fi LAN IP (e.g. http://192.168.31.5:5000).",
                statusText = "Server notice: 10.0.2.2 unreachable from physical phone."
            )
        }

        val isMissingKey = if (error is ApiHttpException) {
            error.errorCode == "missing_api_key" ||
                error.providerConfigured == false ||
                (error.statusCode == 503 && (
                    msg.contains("not configured", ignoreCase = true) ||
                        msg.contains("SEARCHAPI_API_KEY", ignoreCase = true) ||
                        msg.contains("SERPAPI_API_KEY", ignoreCase = true)
                    ))
        } else {
            msg.contains("not configured", ignoreCase = true) ||
                msg.contains("SEARCHAPI_API_KEY", ignoreCase = true) ||
                msg.contains("SERPAPI_API_KEY", ignoreCase = true)
        }

        if (isMissingKey) {
            return CompareErrorUi(
                title = "Search Provider Key Required",
                message = "Live Google Shopping price comparison requires a SearchApi key configured on the backend.\n\nAdd SEARCHAPI_API_KEY to your backend environment variables to enable live search across stores.",
                statusText = "Notice: SearchApi key not configured on backend."
            )
        }

        val isQuotaExceeded = (error is ApiHttpException && (
            error.statusCode == 429 || error.errorCode == "quota_exceeded"
            )) ||
            msg.contains("quota", ignoreCase = true) ||
            msg.contains("rate limit", ignoreCase = true)

        if (isQuotaExceeded) {
            return CompareErrorUi(
                title = "Search Quota Reached",
                message = "The SearchApi provider is configured on the backend, but its search quota or rate limit has been reached.\n\nPlease try again later or update the backend SearchApi plan/key.",
                statusText = "Search quota reached: $msg"
            )
        }

        val isInvalidKey = error is ApiHttpException && (
            error.errorCode == "invalid_api_key" ||
                error.statusCode in setOf(401, 403) ||
                (error.statusCode == 502 && (
                    msg.contains("unauthorized", ignoreCase = true) ||
                        msg.contains("invalid or unauthorized", ignoreCase = true)
                    ))
            )

        if (isInvalidKey) {
            return CompareErrorUi(
                title = "Search Provider Key Invalid",
                message = "The SearchApi key configured on the backend was rejected (unauthorized).\n\nPlease verify SEARCHAPI_API_KEY in the backend settings.",
                statusText = "Notice: Backend SearchApi key unauthorized."
            )
        }

        val isTimeout = (error is ApiHttpException && (
            error.statusCode == 504 || error.errorCode == "provider_timeout"
            )) ||
            error is SocketTimeoutException ||
            msg.contains("timed out", ignoreCase = true)

        if (isTimeout) {
            return CompareErrorUi(
                title = "Search Request Timed Out",
                message = "The server took too long to respond (Render free tier may be waking up, or the search provider timed out).\n\nTap Retry in a few seconds.",
                statusText = "Search timed out. Please retry."
            )
        }

        if (error is UnknownHostException || error is ConnectException || error is SSLException) {
            return CompareErrorUi(
                title = "Connection Unavailable",
                message = "Could not reach server at $serverUrl:\n$msg\n\nCheck your internet connection and tap Retry.",
                statusText = "Connection error: $msg"
            )
        }

        if (error is ApiHttpException) {
            return CompareErrorUi(
                title = "Price Search Unavailable",
                message = "Server error (HTTP ${error.statusCode}) at $serverUrl:\n$msg",
                statusText = "Search notice: $msg"
            )
        }

        return CompareErrorUi(
            title = "Price Search Unavailable",
            message = "Could not reach server at $serverUrl:\n$msg",
            statusText = "Search notice: $msg"
        )
    }
}
