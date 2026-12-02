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
    fun `429 quota error mentioning SearchApi is NOT misclassified as missing key`() {
        val error = ApiHttpException(
            statusCode = 429,
            errorCode = "quota_exceeded",
            providerConfigured = true,
            message = "SearchApi free search quota exhausted or rate limit reached. Please try again later."
        )

        val ui = CompareErrorClassifier.classify(error, prodUrl, isEmulator = false)

        assertEquals("Search Quota Reached", ui.title)
        assertFalse(ui.title.contains("Key Required"))
        assertFalse(ui.statusText.contains("not configured"))
        assertTrue(ui.message.contains("quota", ignoreCase = true))
    }

    @Test
    fun `legacy exception with SearchApi quota message is classified as quota reached`() {
        val error = Exception("SearchApi free search quota exhausted or rate limit reached.")

        val ui = CompareErrorClassifier.classify(error, prodUrl, isEmulator = false)

        assertEquals("Search Quota Reached", ui.title)
        assertFalse(ui.statusText.contains("not configured"))
    }

    @Test
    fun `503 missing key error is classified as Search Provider Key Required`() {
        val error = ApiHttpException(
            statusCode = 503,
            errorCode = "missing_api_key",
            providerConfigured = false,
            message = "SearchApi key not configured on backend. Add SEARCHAPI_API_KEY to your .env file."
        )

        val ui = CompareErrorClassifier.classify(error, prodUrl, isEmulator = false)

        assertEquals("Search Provider Key Required", ui.title)
        assertEquals("Notice: SearchApi key not configured on backend.", ui.statusText)
    }

    @Test
    fun `502 invalid SearchApi key is classified as invalid key not missing key`() {
        val error = ApiHttpException(
            statusCode = 502,
            errorCode = "invalid_api_key",
            providerConfigured = true,
            message = "Invalid or unauthorized SearchApi key. Please check your SEARCHAPI_API_KEY in .env."
        )

        val ui = CompareErrorClassifier.classify(error, prodUrl, isEmulator = false)

        assertEquals("Search Provider Key Invalid", ui.title)
        assertFalse(ui.statusText.contains("not configured"))
    }

    @Test
    fun `502 generic SearchApi error is NOT misclassified as missing key`() {
        val error = ApiHttpException(
            statusCode = 502,
            errorCode = "provider_error",
            providerConfigured = true,
            message = "SearchApi returned HTTP 500"
        )

        val ui = CompareErrorClassifier.classify(error, prodUrl, isEmulator = false)

        assertEquals("Price Search Unavailable", ui.title)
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
        assertEquals("Search Request Timed Out", timeoutUi.title)

        val http504Ui = CompareErrorClassifier.classify(
            ApiHttpException(504, "provider_timeout", true, "Search request timed out. Please try again."),
            prodUrl,
            isEmulator = false
        )
        assertEquals("Search Request Timed Out", http504Ui.title)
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
