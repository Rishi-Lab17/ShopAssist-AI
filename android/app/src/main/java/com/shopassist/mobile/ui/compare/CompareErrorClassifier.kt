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
                        msg.contains("GEMINI_API_KEY", ignoreCase = true) ||
                        msg.contains("SEARCHAPI_API_KEY", ignoreCase = true)
                    ))
        } else {
            msg.contains("not configured", ignoreCase = true) ||
                msg.contains("GEMINI_API_KEY", ignoreCase = true)
        }

        if (isMissingKey) {
            return CompareErrorUi(
                title = "Gemini API Key Required",
                message = "AI product research requires GEMINI_API_KEY configured on the backend.\n\nAdd GEMINI_API_KEY to your backend environment variables to enable research.",
                statusText = "Notice: Gemini API key not configured on backend."
            )
        }

        val isGroundingUnavailable = error is ApiHttpException && (
            error.errorCode == "grounding_unavailable" ||
                error.errorCode == "grounding_quota_exceeded"
            )

        if (isGroundingUnavailable) {
            return CompareErrorUi(
                title = "Live Web Grounding Unavailable",
                message = msg,
                statusText = "Grounding unavailable: $msg"
            )
        }

        val isQuotaOrRateLimit = (error is ApiHttpException && (
            error.statusCode == 429 ||
                error.errorCode == "quota_exceeded" ||
                error.errorCode == "rate_limited"
            )) ||
            msg.contains("quota", ignoreCase = true) ||
            msg.contains("rate limit", ignoreCase = true)

        if (isQuotaOrRateLimit) {
            return CompareErrorUi(
                title = "Search Usage Quota Reached",
                message = "The web search or AI provider quota/rate limit was reached.\n\nPlease try again shortly or check your provider quota settings.",
                statusText = "Usage quota reached: $msg"
            )
        }

        val isInvalidKey = error is ApiHttpException && (
            error.errorCode == "invalid_api_key" ||
                error.statusCode in setOf(401, 403) ||
                (error.statusCode == 502 && (
                    msg.contains("unauthorized", ignoreCase = true) ||
                        msg.contains("authorize", ignoreCase = true) ||
                        msg.contains("API key", ignoreCase = true) ||
                        msg.contains("invalid", ignoreCase = true)
                    ))
            )

        if (isInvalidKey) {
            return CompareErrorUi(
                title = "Search / AI Key Invalid",
                message = "A backend search or Gemini API key was rejected.\n\nPlease verify environment keys on the backend server.",
                statusText = "Notice: Backend provider key rejected."
            )
        }

        val isTimeout = (error is ApiHttpException && (
            error.statusCode == 504 || error.errorCode == "provider_timeout"
            )) ||
            error is SocketTimeoutException ||
            msg.contains("timed out", ignoreCase = true)

        if (isTimeout) {
            return CompareErrorUi(
                title = "Research Request Timed Out",
                message = "The server took too long to respond (Render free tier may be waking up).\n\nTap Retry in a few seconds.",
                statusText = "Request timed out. Please retry."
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
                title = "Product Research Unavailable",
                message = "Server error (HTTP ${error.statusCode}) at $serverUrl:\n$msg",
                statusText = "Research notice: $msg"
            )
        }

        return CompareErrorUi(
            title = "Product Research Unavailable",
            message = "Could not reach server at $serverUrl:\n$msg",
            statusText = "Research notice: $msg"
        )
    }
}
