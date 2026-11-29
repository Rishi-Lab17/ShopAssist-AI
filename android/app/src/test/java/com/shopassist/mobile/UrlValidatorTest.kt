package com.shopassist.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlValidatorTest {

    @Test
    fun testNormalizeUrlWithHttp() {
        val result = UrlValidator.normalizeUrl("http://192.168.1.50:5000")
        assertEquals("http://192.168.1.50:5000", result)
    }

    @Test
    fun testNormalizeUrlWithHttps() {
        val result = UrlValidator.normalizeUrl("https://shopassist.example.com")
        assertEquals("https://shopassist.example.com", result)
    }

    @Test
    fun testNormalizeUrlPrependsHttp() {
        val result = UrlValidator.normalizeUrl("192.168.1.25:5000")
        assertEquals("http://192.168.1.25:5000", result)
    }

    @Test
    fun testNormalizeUrlTrimsWhitespace() {
        val result = UrlValidator.normalizeUrl("   http://localhost:5000   ")
        assertEquals("http://localhost:5000", result)
    }

    @Test
    fun testNormalizeUrlNullOrEmpty() {
        assertNull(UrlValidator.normalizeUrl(null))
        assertNull(UrlValidator.normalizeUrl(""))
        assertNull(UrlValidator.normalizeUrl("   "))
    }

    @Test
    fun testNormalizeUrlInvalid() {
        assertNull(UrlValidator.normalizeUrl("http://"))
        assertNull(UrlValidator.normalizeUrl("not an url @@##$$"))
    }

    @Test
    fun testIsValidHttpUrl() {
        assertTrue(UrlValidator.isValidHttpUrl("http://192.168.31.5:5000"))
        assertTrue(UrlValidator.isValidHttpUrl("https://example.com"))
        assertTrue(UrlValidator.isValidHttpUrl("10.0.2.2:5000"))
        assertFalse(UrlValidator.isValidHttpUrl(""))
        assertFalse(UrlValidator.isValidHttpUrl(null))
        assertFalse(UrlValidator.isValidHttpUrl("http://"))
    }

    @Test
    fun testIsLocalOrPrivateHost() {
        assertTrue(UrlValidator.isLocalOrPrivateHost("localhost"))
        assertTrue(UrlValidator.isLocalOrPrivateHost("127.0.0.1"))
        assertTrue(UrlValidator.isLocalOrPrivateHost("10.0.2.2"))
        assertTrue(UrlValidator.isLocalOrPrivateHost("192.168.1.100"))
        assertTrue(UrlValidator.isLocalOrPrivateHost("10.1.2.3"))

        assertFalse(UrlValidator.isLocalOrPrivateHost("google.com"))
        assertFalse(UrlValidator.isLocalOrPrivateHost("amazon.in"))
        assertFalse(UrlValidator.isLocalOrPrivateHost(null))
    }
}
