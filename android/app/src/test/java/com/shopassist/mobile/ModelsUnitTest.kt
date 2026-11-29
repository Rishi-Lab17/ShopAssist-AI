package com.shopassist.mobile

import com.shopassist.mobile.data.models.ChatMessage
import com.shopassist.mobile.data.models.MessageSender
import com.shopassist.mobile.data.models.PriceAlertItem
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.ServerHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsUnitTest {

    @Test
    fun testChatMessageCreation() {
        val userMsg = ChatMessage(sender = MessageSender.USER, text = "Hello AI")
        assertEquals(MessageSender.USER, userMsg.sender)
        assertEquals("Hello AI", userMsg.text)
        assertFalse(userMsg.isTyping)
        assertFalse(userMsg.isError)

        val typingMsg = ChatMessage(sender = MessageSender.ASSISTANT, text = "Thinking...", isTyping = true)
        assertTrue(typingMsg.isTyping)

        val errorMsg = ChatMessage(sender = MessageSender.ASSISTANT, text = "Failed", isError = true)
        assertTrue(errorMsg.isError)
    }

    @Test
    fun testPriceAlertItemProperties() {
        val alert = PriceAlertItem(
            id = 42,
            product = "Sony WH-1000XM5",
            targetPrice = 299.99,
            store = "Amazon",
            currentPrice = 329.00,
            currentSource = "Amazon",
            currentTitle = "Sony WH-1000XM5 Wireless Headphones",
            productUrl = "https://amazon.com/dp/B09XS7JWHH",
            status = "waiting",
            lastChecked = "2026-11-29T10:00:00Z",
            nextCheck = "2026-11-30T10:00:00Z",
            alerted = false,
            lastError = null,
            createdAt = "2026-11-28T10:00:00Z",
            email = "shopper@example.com"
        )

        assertEquals(42, alert.id)
        assertEquals("Sony WH-1000XM5", alert.product)
        assertEquals(299.99, alert.targetPrice, 0.001)
        assertEquals(329.00, alert.currentPrice ?: 0.0, 0.001)
        assertEquals("Amazon", alert.store)
        assertEquals("waiting", alert.status)
        assertFalse(alert.alerted)
        assertEquals("shopper@example.com", alert.email)
    }

    @Test
    fun testProductSearchResultProperties() {
        val product = ProductSearchResult(
            title = "Apple MacBook Air M3",
            price = "$999.00",
            store = "Best Buy",
            thumbnail = "https://example.com/thumb.jpg",
            productUrl = "https://bestbuy.com/item/123",
            rating = 4.8,
            reviews = 1520,
            delivery = "Free 2-day delivery"
        )

        assertEquals("Apple MacBook Air M3", product.title)
        assertEquals("$999.00", product.price)
        assertEquals("Best Buy", product.store)
        assertEquals(4.8, product.rating ?: 0.0, 0.01)
        assertEquals(1520, product.reviews)
        assertEquals("Free 2-day delivery", product.delivery)
    }

    @Test
    fun testServerHealthProperties() {
        val health = ServerHealth(
            status = "healthy",
            service = "ShopAssist AI",
            geminiConfigured = true,
            geminiModel = "gemini-3.5-flash-lite",
            serpapiConfigured = true,
            checkIntervalHours = 24,
            maxAlertsPerEmail = 7,
            serverTime = "2026-11-29T12:00:00Z"
        )

        assertEquals("healthy", health.status)
        assertEquals("ShopAssist AI", health.service)
        assertTrue(health.geminiConfigured)
        assertTrue(health.serpapiConfigured)
        assertEquals(24, health.checkIntervalHours)
        assertEquals(7, health.maxAlertsPerEmail)
    }
}
