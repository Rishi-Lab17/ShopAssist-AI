package com.shopassist.mobile

import com.shopassist.mobile.data.api.ApiHttpException
import com.shopassist.mobile.ui.compare.CompareErrorClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class CompareErrorClassifierTest {

    private val prodUrl = "https://shopassist-ai-f6hl.onrender.com"

    @Test
    fun `429 quota error is classified as AI Usage Quota Reached and NOT missing key`() {
        val error = ApiHttpException(
            statusCode = 429,
            errorCode = "quota_exceeded",
            providerConfigured = true,
            message = "Gemini API quota limit reached. Please wait for quota reset or check your Gemini API plan."
        )

        val ui = CompareErrorClassifier.classify(error, prodUrl, isEmulator = false)

        assertEquals("AI Usage Quota Reached", ui.title)
        assertFalse(ui.title.contains("Key Required"))
        assertFalse(ui.statusText.contains("not configured"))
        assertTrue(ui.message.contains("quota", ignoreCase = true))
    }

    @Test
    fun `429 rate_limited error is classified as AI Usage Quota Reached`() {
        val error = ApiHttpException(
            statusCode = 429,
            errorCode = "rate_limited",
            providerConfigured = true,
            message = "Gemini API rate limit reached due to too many requests."
        )

        val ui = CompareErrorClassifier.classify(error, prodUrl, isEmulator = false)

        assertEquals("AI Usage Quota Reached", ui.title)
        assertFalse(ui.statusText.contains("not configured"))
    }

    @Test
    fun `503 missing_api_key error is classified as Gemini API Key Required`() {
        val error = ApiHttpException(
            statusCode = 503,
            errorCode = "missing_api_key",
            providerConfigured = false,
            message = "Gemini is not configured on backend. Add GEMINI_API_KEY to your environment."
        )

        val ui = CompareErrorClassifier.classify(error, prodUrl, isEmulator = false)

        assertEquals("Gemini API Key Required", ui.title)
        assertEquals("Notice: Gemini API key not configured on backend.", ui.statusText)
    }

    @Test
    fun `grounding_unavailable and grounding_quota_exceeded are classified distinctly`() {
        val unavailable = ApiHttpException(
            statusCode = 503,
            errorCode = "grounding_unavailable",
            providerConfigured = true,
            message = "Google Search grounding did not return verified web sources."
        )
        val ui1 = CompareErrorClassifier.classify(unavailable, prodUrl, isEmulator = false)
        assertEquals("Live Web Grounding Unavailable", ui1.title)

        val quota = ApiHttpException(
            statusCode = 429,
            errorCode = "grounding_quota_exceeded",
            providerConfigured = true,
            message = "Google Search grounding quota is exhausted or unavailable on this Gemini API tier."
        )
        val ui2 = CompareErrorClassifier.classify(quota, prodUrl, isEmulator = false)
        assertEquals("Live Web Grounding Unavailable", ui2.title)
    }

    @Test
    fun `502 invalid_api_key is classified as Gemini API Key Invalid`() {
        val error = ApiHttpException(
            statusCode = 502,
            errorCode = "invalid_api_key",
            providerConfigured = true,
            message = "Gemini could not authorize this request. Check that GEMINI_API_KEY is active and valid."
        )

        val ui = CompareErrorClassifier.classify(error, prodUrl, isEmulator = false)

        assertEquals("Gemini API Key Invalid", ui.title)
        assertFalse(ui.statusText.contains("not configured"))
    }

    @Test
    fun `502 generic provider error is NOT misclassified as missing key`() {
        val error = ApiHttpException(
            statusCode = 502,
            errorCode = "provider_error",
            providerConfigured = true,
            message = "Gemini returned an unreadable format."
        )

        val ui = CompareErrorClassifier.classify(error, prodUrl, isEmulator = false)

        assertEquals("Product Research Unavailable", ui.title)
        assertTrue(ui.message.contains("HTTP 502"))
        assertFalse(ui.statusText.contains("not configured"))
    }

    @Test
    fun `504 or SocketTimeoutException is classified as timeout`() {
        val timeoutUi = CompareErrorClassifier.classify(
            SocketTimeoutException("Read timed out"),
            prodUrl,
            isEmulator = false
        )
        assertEquals("Research Request Timed Out", timeoutUi.title)

        val http504Ui = CompareErrorClassifier.classify(
            ApiHttpException(504, "provider_timeout", true, "Product research request timed out."),
            prodUrl,
            isEmulator = false
        )
        assertEquals("Research Request Timed Out", http504Ui.title)
    }

    @Test
    fun `UnknownHostException is classified as connection unavailable`() {
        val ui = CompareErrorClassifier.classify(
            UnknownHostException("Unable to resolve host"),
            prodUrl,
            isEmulator = false
        )
        assertEquals("Connection Unavailable", ui.title)
    }
}
